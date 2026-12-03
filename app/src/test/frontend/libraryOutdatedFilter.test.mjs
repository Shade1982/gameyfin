import assert from "node:assert/strict";
import {readFileSync} from "node:fs";
import {test} from "node:test";
import {runInNewContext} from "node:vm";
import ts from "typescript";

const source = readFileSync(new URL("../../main/frontend/components/general/library/LibraryManagementGames.tsx", import.meta.url), "utf8");
const compiled = ts.transpileModule(source, {
    compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX}
}).outputText;

function fixture() {
    const values = [];
    const previousEffects = [];
    const overlays = Array.from({length: 4}, () => ({
        isOpen: false, open() { this.isOpen = true; }, close() { this.isOpen = false; }, setOpen(value) { this.isOpen = value; }
    }));
    const games = [
        {id: 1, title: "Alpha", matchConfirmed: true, createdAt: "2024-01-01"},
        {id: 2, title: "Beta", matchConfirmed: false, createdAt: "2024-01-01"},
        {id: 3, title: "Gamma", matchConfirmed: true, createdAt: "2024-01-01"}
    ];
    const tasks = {finishedCount: {}};
    const requests = [];
    let stateIndex, effectIndex, overlayIndex, elements;
    const jsx = (type, props) => {
        const element = {type, props};
        elements.push(element);
        return element;
    };
    const select = Object.assign(function Select() {}, {Trigger: "Trigger", Value: "Value", Indicator: "Indicator", Popover: "Popover"});
    const listBox = Object.assign(function ListBox() {}, {Item: "Item", ItemIndicator: "ItemIndicator"});
    const table = Object.assign(function Table() {}, {
        ScrollContainer: "ScrollContainer", Content: "Content", Header: "Header", Column: "Column",
        SortableColumnHeader: "SortableColumnHeader", Body: "Body", Row: "Row", Cell: "Cell"
    });
    const ui = {Button: "Button", Input: "Input", Link: "Link", ListBox: listBox, Select: select, Table: table,
        TableLayout: "TableLayout", Tooltip: Object.assign(function Tooltip() {}, {Content: "TooltipContent"}),
        Virtualizer: "Virtualizer", useOverlayState: () => overlays[overlayIndex++]};
    const dependencies = {
        "react/jsx-runtime": {jsx, jsxs: jsx, Fragment: "Fragment"},
        "react": {
            useState(initial) {
                const index = stateIndex++;
                if (!(index in values)) values[index] = initial;
                return [values[index], value => { values[index] = value; }];
            },
            useMemo: fn => fn(),
            useEffect(effect, deps) {
                const index = effectIndex++;
                const previous = previousEffects[index];
                if (!previous || deps.some((value, i) => value !== previous.deps[i])) {
                    previous?.cleanup?.();
                    previousEffects[index] = {deps, cleanup: effect()};
                }
            }
        },
        "@heroui/react": ui,
        "@phosphor-icons/react": {},
        "valtio/react": {useSnapshot: value => value},
        "Frontend/state/GameState": {gameState: {gamesByLibraryId: {1: games}}},
        "Frontend/state/TaskState": {taskState: tasks},
        "Frontend/util/useMediaQuery": {useMediaQuery: () => false},
        "Frontend/util/utils": {metadataCompleteness: () => 0},
        "Frontend/generated/endpoints": {
            GameEndpoint: {},
            GameVersionEndpoint: {getOutdatedGameIds: libraryId => new Promise((resolve, reject) => {
                requests.push({libraryId, resolve, reject});
            })}
        }
    };
    const exports = {};
    runInNewContext(`(function(require, exports) {${compiled}\n})`, {Set})(
        name => dependencies[name] ?? {__esModule: true, default: name}, exports
    );
    return {
        requests, tasks, overlays,
        render() {
            stateIndex = effectIndex = overlayIndex = 0;
            elements = [];
            exports.default({library: {id: 1}});
            return elements;
        },
        find(type) { return elements.find(element => element.type === (type === "Select" ? select : type)); },
        role(role) { return elements.find(element => element.props?.role === role); },
        option(id) { return elements.find(element => element.type === "Item" && element.props.id === id); }
    };
}

test("outdated filter uses library results, search, and preserves existing filter options", async () => {
    const f = fixture();
    f.render();
    for (const id of ["all", "confirmed", "nonConfirmed", "outdated"]) assert.ok(f.option(id));
    f.find("Select").props.onChange("confirmed");
    f.render();
    assert.deepEqual(Array.from(f.find("Body").props.items, game => game.id), [1, 3]);
    f.find("Select").props.onChange("nonConfirmed");
    f.render();
    assert.deepEqual(Array.from(f.find("Body").props.items, game => game.id), [2]);
    f.find("Select").props.onChange("outdated");
    f.render();
    assert.equal(f.requests[0].libraryId, 1);
    assert.ok(f.find("p").props.role === "status");
    f.requests[0].resolve([2, 3]);
    await Promise.resolve();
    f.render();
    assert.deepEqual(Array.from(f.find("Body").props.items, game => game.id), [2, 3]);
    f.find("Input").props.onChange({target: {value: "gamma"}});
    f.render();
    assert.deepEqual(Array.from(f.find("Body").props.items, game => game.id), [3]);
});

test("outdated filter reports errors, retries, and reloads after editing or version refresh", async () => {
    const f = fixture();
    f.render();
    f.find("Select").props.onChange("outdated");
    f.render();
    f.requests[0].reject(new Error("offline"));
    await Promise.resolve();
    await Promise.resolve();
    f.render();
    assert.ok(f.role("alert"));
    f.find("Button").props.onPress();
    f.render();
    f.requests[1].resolve([1]);
    await Promise.resolve();
    f.render();
    assert.deepEqual(Array.from(f.find("Body").props.items, game => game.id), [1]);

    f.overlays[0].isOpen = true;
    f.render();
    f.overlays[0].isOpen = false;
    f.render();
    assert.equal(f.requests.length, 3);
    f.tasks.finishedCount["game-version-refresh"] = 1;
    f.render();
    assert.equal(f.requests.length, 4);
    f.requests[2].resolve([2]);
    f.requests[3].resolve([3]);
    await Promise.resolve();
    f.render();
    assert.deepEqual(Array.from(f.find("Body").props.items, game => game.id), [3]);
});
