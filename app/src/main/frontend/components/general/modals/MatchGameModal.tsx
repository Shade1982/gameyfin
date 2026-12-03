import GameSearchResults from "./GameSearchResults";
import ResponsiveDialog from "Frontend/components/layout/ResponsiveDialog";
import {Button, Input, Modal, Spinner, Tooltip} from "@heroui/react";
import React, {useEffect, useState} from "react";
import {
    ArrowRightIcon,
    LinkIcon,
    ListMagnifyingGlassIcon,
    MagnifyingGlassIcon,
    PlusCircleIcon,
    PushPinIcon,
    WarningIcon,
    XIcon
} from "@phosphor-icons/react";
import InspectMetadataSourcesModal from "./InspectMetadataSourcesModal";
import {GameEndpoint} from "Frontend/generated/endpoints";
import GameSearchResultDto from "Frontend/generated/org/gameyfin/app/games/dto/GameSearchResultDto";
import {useSnapshot} from "valtio/react";
import {libraryState} from "Frontend/state/LibraryState";
import ExternalProviderIdDto from "Frontend/generated/org/gameyfin/app/core/plugins/dto/ExternalProviderIdDto";
import LibraryAdminDto from "Frontend/generated/org/gameyfin/app/libraries/dto/LibraryAdminDto";

interface MatchGameModalProps {
    path: string;
    libraryId: number;
    replaceGameId?: number;
    initialSearchTerm: string;
    isOpen: boolean;
    onOpenChange: (isOpen: boolean) => void;
}

export default function MatchGameModal({
                                           path,
                                           libraryId,
                                           replaceGameId,
                                           initialSearchTerm,
                                           isOpen,
                                           onOpenChange
                                       }: MatchGameModalProps) {
    const [searchTerm, setSearchTerm] = useState("");
    const [searchResults, setSearchResults] = useState<GameSearchResultDto[]>([]);
    const [isSearching, setIsSearching] = useState(false);
    const [isMatching, setIsMatching] = useState<string | null>(null);
    const [combineBase, setCombineBase] = useState<GameSearchResultDto | null>(null);
    // Set once the main match is chosen and the user is picking a base game to fill its missing metadata
    const [primary, setPrimary] = useState<{ ids: Record<string, ExternalProviderIdDto>, label: string } | null>(null);

    const [inspected, setInspected] = useState<{
        ids: Record<string, ExternalProviderIdDto>,
        supplementIds?: Record<string, ExternalProviderIdDto>,
        label: string
    } | null>(null);

    // Fields pinned to a source in the inspector. They belong to one exact selection of results and only apply to it.
    const [pinned, setPinned] = useState<{ selection: string, overrides: Record<string, string> } | null>(null);

    const librariesState = useSnapshot(libraryState).state;

    useEffect(() => {
        setSearchTerm(initialSearchTerm);
        setSearchResults([]);
        setCombineBase(null);
        setPrimary(null);
        setInspected(null);
        setPinned(null);
    }, [isOpen]);

    // Inspects exactly what picking this result would merge, including a pending combine or base game
    function inspect(result: GameSearchResultDto) {
        const itemLabel = combineBase ? `${label(combineBase)} + ${label(result)}` : label(result);
        const {ids, supplementIds} = selectionFor(result);
        setInspected({
            ids,
            supplementIds,
            label: primary ? `${primary.label} + base ${itemLabel}` : itemLabel
        });
    }

    // Combining unions the provider IDs; the backend merges them by plugin priority as usual
    function selectedIds(result: GameSearchResultDto) {
        return combineBase ? {...combineBase.originalIds, ...result.originalIds} : result.originalIds;
    }

    // Which provider IDs picking this result would merge, as the main match and (optionally) the base game
    function selectionFor(result: GameSearchResultDto) {
        return primary
            ? {ids: primary.ids, supplementIds: selectedIds(result)}
            : {ids: selectedIds(result), supplementIds: undefined};
    }

    function selectionKey(ids: Record<string, ExternalProviderIdDto>, supplementIds?: Record<string, ExternalProviderIdDto>) {
        const part = (map?: Record<string, ExternalProviderIdDto>) =>
            Object.values(map ?? {}).map(id => `${id.pluginId}:${id.externalProviderId}`).sort().join(",");
        return `${part(ids)}|${part(supplementIds)}`;
    }

    function pinsFor(result: GameSearchResultDto): Record<string, string> {
        const {ids, supplementIds} = selectionFor(result);
        return pinned?.selection === selectionKey(ids, supplementIds) ? pinned.overrides : {};
    }

    async function matchGame(result: GameSearchResultDto) {
        const {ids, supplementIds} = selectionFor(result);
        const overrides = pinsFor(result);
        await GameEndpoint.matchManually(ids, path, libraryId, replaceGameId, supplementIds, overrides);
    }

    function addBaseGame(result: GameSearchResultDto) {
        setPrimary({
            ids: selectedIds(result),
            label: combineBase ? `${label(combineBase)} + ${label(result)}` : label(result)
        });
        setCombineBase(null);
    }

    // Check if result has any providers in common with the selected base (combine or primary)
    function hasOverlappingProviders(result: GameSearchResultDto): boolean {
        const base = primary ? primary.ids : combineBase?.originalIds;
        if (!base) return false;
        return Object.keys(result.originalIds).some(key => key in base);
    }

    // Check if result shares ALL providers with the selected base (completely redundant)
    function sharesAllProviders(result: GameSearchResultDto): boolean {
        const base = primary ? primary.ids : combineBase?.originalIds;
        if (!base) return false;
        const baseProviders = Object.keys(base);
        const resultProviders = Object.keys(result.originalIds);
        return baseProviders.length > 0 && 
               resultProviders.length > 0 &&
               baseProviders.length === resultProviders.length &&
               baseProviders.every(key => key in result.originalIds);
    }

    function label(result: GameSearchResultDto) {
        return `${result.title} (${result.release ? new Date(result.release).getFullYear() : "unknown"})`;
    }

    async function search() {
        setIsSearching(true);
        const results = await GameEndpoint.getPotentialMatches(searchTerm, (librariesState[libraryId] as LibraryAdminDto).platforms);
        setSearchResults(results);
        setIsSearching(false);
    }

    return (
        <Modal>
            <Modal.Backdrop isOpen={isOpen} onOpenChange={onOpenChange}
                            isDismissable={!isSearching && !isMatching}>
                <ResponsiveDialog size="lg" className="max-w-5xl">
                    <Modal.Dialog>
                        {({close}) => (
                            <Modal.Body className="my-4">
                                <div className="flex flex-col items-center">
                                    <pre className="max-w-full whitespace-pre-wrap wrap-anywhere">{path}</pre>
                                </div>
                                <div className="flex flex-row gap-2 mb-4">
                                    <Input aria-label="Search games" value={searchTerm}
                                           onChange={(e) => setSearchTerm(e.target.value)}
                                           onKeyDown={async (e) => {
                                               if (e.key === "Enter") {
                                                   e.preventDefault();
                                                   await search();
                                               }
                                           }}
                                           className="flex-1"
                                    />
                                    <Button isIconOnly aria-label="Search games" onPress={search} variant="primary"
                                            isPending={isSearching}>
                                        {isSearching ? <Spinner size="sm" color="current"/> : <MagnifyingGlassIcon/>}
                                    </Button>
                                </div>

                                {primary && (
                                    <div className="flex flex-row items-center gap-2 mb-4">
                                        <p className="flex-1 text-sm">
                                            Selected: <b>{primary.label}</b>. Now pick the base game. It only fills
                                            metadata that the selected result is missing and never replaces any.
                                        </p>
                                        <Button size="sm" variant="tertiary" isDisabled={isMatching !== null}
                                                onPress={() => {
                                                    setPrimary(null);
                                                    setCombineBase(null);
                                                }}>
                                            <XIcon/> Cancel
                                        </Button>
                                    </div>
                                )}

                                {combineBase && (
                                    <div className="flex flex-row items-center gap-2 mb-4">
                                        <p className="flex-1 text-sm">
                                            Combining with <b>{label(combineBase)}</b>. Pick the second result that
                                            describes the same game. If sources overlap, values from the first result take priority.
                                        </p>
                                        <Button size="sm" variant="tertiary" isDisabled={isMatching !== null}
                                                onPress={() => setCombineBase(null)}>
                                            <XIcon/> Cancel
                                        </Button>
                                    </div>
                                )}

                                <div>
                                    <GameSearchResults results={searchResults} dependencies={[combineBase, primary, pinned, isMatching]} actions={item => (
                                        <div className="flex flex-row gap-1">
                                            <Tooltip>
                                                <Tooltip.Trigger>
                                                    <Button isIconOnly size="sm" variant="tertiary"
                                                            aria-label="Inspect metadata sources"
                                                            isDisabled={isMatching !== null || item.id === combineBase?.id || sharesAllProviders(item)}
                                                            onPress={() => inspect(item)}>
                                                        <ListMagnifyingGlassIcon/>
                                                    </Button>
                                                </Tooltip.Trigger>
                                                <Tooltip.Content placement="bottom">Inspect metadata sources</Tooltip.Content>
                                            </Tooltip>
                                            {hasOverlappingProviders(item) && !sharesAllProviders(item) && (
                                                <Tooltip>
                                                    <Tooltip.Trigger>
                                                        <span className="flex items-center px-1 text-warning">
                                                            <WarningIcon size={16} weight="fill"/>
                                                        </span>
                                                    </Tooltip.Trigger>
                                                    <Tooltip.Content placement="bottom">
                                                        {combineBase 
                                                            ? "This result shares a source with the base. Values from the base will take priority."
                                                            : "This result shares a source with the primary. Only missing metadata will be used."}
                                                    </Tooltip.Content>
                                                </Tooltip>
                                            )}
                                            {Object.keys(pinsFor(item)).length > 0 && (
                                                <Tooltip>
                                                    <Tooltip.Trigger>
                                                        <span className="flex items-center px-1 text-success">
                                                            <PushPinIcon size={16} weight="fill"/>
                                                        </span>
                                                    </Tooltip.Trigger>
                                                    <Tooltip.Content placement="bottom">
                                                        {Object.keys(pinsFor(item)).length} field(s) pinned to a chosen source
                                                    </Tooltip.Content>
                                                </Tooltip>
                                            )}
                                            {combineBase === null && (
                                                <Tooltip>
                                                    <Tooltip.Trigger>
                                                        <Button isIconOnly size="sm" variant="tertiary"
                                                                aria-label="Combine with another result"
                                                                isDisabled={isMatching !== null}
                                                                onPress={() => setCombineBase(item)}>
                                                            <LinkIcon/>
                                                        </Button>
                                                    </Tooltip.Trigger>
                                                    <Tooltip.Content placement="bottom">Combine with another result</Tooltip.Content>
                                                </Tooltip>
                                            )}
                                            {primary === null && (
                                                <Tooltip>
                                                    <Tooltip.Trigger>
                                                        <Button isIconOnly size="sm" variant="tertiary"
                                                                aria-label="Add base game"
                                                                isDisabled={isMatching !== null || item.id === combineBase?.id || sharesAllProviders(item)}
                                                                onPress={() => addBaseGame(item)}>
                                                            <PlusCircleIcon/>
                                                        </Button>
                                                    </Tooltip.Trigger>
                                                    <Tooltip.Content placement="bottom">
                                                        Select this, then add a base game for missing metadata
                                                    </Tooltip.Content>
                                                </Tooltip>
                                            )}
                                            <Tooltip>
                                                <Tooltip.Trigger>
                                                    <Button isIconOnly size="sm"
                                                            aria-label={combineBase ? "Combine with this result" : primary ? "Use as base game" : `Pick ${item.title}`}
                                                            isDisabled={isMatching !== null || item.id === combineBase?.id || sharesAllProviders(item)}
                                                            isPending={isMatching === item.id}
                                                            onPress={async () => {
                                                                setIsMatching(item.id);
                                                                await matchGame(item);
                                                                setIsMatching(null);
                                                                close();
                                                            }}>
                                                        {isMatching === item.id ? <Spinner size="sm" color="current"/> :
                                                            <ArrowRightIcon/>}
                                                    </Button>
                                                </Tooltip.Trigger>
                                                <Tooltip.Content placement="bottom">
                                                    {combineBase ? "Combine with this result" : primary ? "Use as base game" : "Pick this result"}
                                                </Tooltip.Content>
                                            </Tooltip>
                                        </div>
                                    )}/>
                                </div>
                            </Modal.Body>
                        )}
                    </Modal.Dialog>
                </ResponsiveDialog>
            </Modal.Backdrop>
            {inspected && (
                <InspectMetadataSourcesModal isOpen={true}
                                             onOpenChange={(open) => {
                                                 if (!open) setInspected(null);
                                             }}
                                             originalIds={inspected.ids}
                                             supplementIds={inspected.supplementIds}
                                             label={inspected.label}
                                             overrides={pinned?.selection === selectionKey(inspected.ids, inspected.supplementIds) ? pinned.overrides : {}}
                                             onOverridesChange={(overrides) => setPinned(
                                                 Object.keys(overrides).length > 0
                                                     ? {
                                                         selection: selectionKey(inspected.ids, inspected.supplementIds),
                                                         overrides
                                                     }
                                                     : null
                                             )}/>
            )}
        </Modal>
    );
}