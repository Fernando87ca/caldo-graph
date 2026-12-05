import type { GraphNode, NodeKind, Point, Relation, Side } from "./protocol";

/**
 * Horizontal position follows clean-architecture depth: UI on the left, data sources on the right.
 * Kinds without a depth (models, states, events, other helpers) have no column of their own: they sit below the
 * class they belong to.
 */
const DEPTH: Partial<Record<NodeKind, number>> = {
  composableRouter: 0,
  composablePage: 1,
  composable: 2,
  viewModel: 3,
  navigator: 4,
  useCase: 4,
  repositoryInterface: 5,
  repositoryImpl: 6,
  dataSource: 7,
};

export const isHelper = (kind: NodeKind) => DEPTH[kind] === undefined;

/**
 * Where a node added from [parent] goes; same-depth nodes follow the side of the "+" button that was used.
 * A helper injected into the parent is a dependency like any other, so it goes right instead of below.
 */
export function sideFor(parent: GraphNode, target: GraphNode, buttonSide: Side, injectedIntoParent = false): Side | "below" {
  const parentDepth = DEPTH[parent.kind];
  const targetDepth = DEPTH[target.kind];
  if (targetDepth === undefined) return injectedIntoParent && parentDepth !== undefined ? "right" : "below";
  if (parentDepth === undefined || targetDepth === parentDepth) return buttonSide;
  return targetDepth > parentDepth ? "right" : "left";
}

export interface LayoutInput {
  id: string;
  node: GraphNode;
  width: number;
  height: number;
  /** Node it was expanded from. */
  parent: string | null;
  /** Current position, used to keep the relative order of unrelated nodes. */
  position: Point;
}

export const COLUMN_GAP = 160;
export const ROW_GAP = 40;

const STRUCTURAL = new Set<Relation["kind"]>(["composition", "aggregation", "injection"]);

/**
 * Column layout: one column per depth, rows aligned with connected nodes on the left, helpers below their owner.
 * Injection reads left to right: whatever a class injects goes in the column after it. That covers helpers injected
 * into a layer class and, for projects without the Android layers (a backend, a library), chains of plain classes
 * ("other") injecting each other. An interface sits half a column before the class implementing it.
 * Models only get a column when a class with a column injects them; otherwise they sit below the class they belong to.
 */
export function columnLayout(nodes: LayoutInput[], relations: Relation[]): Map<string, Point> {
  const byId = new Map(nodes.map((n) => [n.id, n]));
  const shown = relations.filter((r) => byId.has(r.source) && byId.has(r.target));
  const neighbours = (id: string) => shown.flatMap((r) => (r.source === id ? [r.target] : r.target === id ? [r.source] : []));
  const injections = shown.filter((r) => r.kind === "injection" && r.source !== r.target);
  const kindOf = (id: string) => byId.get(id)!.node.kind;

  const columns = new Map<string, number>();
  for (const n of nodes) {
    if (isHelper(n.node.kind)) continue;
    const implementsShownInterface = shown.some(
      (r) => r.kind === "implementation" && r.source === n.id && kindOf(r.target) === n.node.kind,
    );
    columns.set(n.id, DEPTH[n.node.kind]! + (implementsShownInterface ? 0.5 : 0));
  }
  // Plain classes that inject other plain classes start a chain of their own.
  for (const r of injections) {
    if (kindOf(r.source) === "other" && kindOf(r.target) === "other" && !injections.some((i) => i.target === r.source)) {
      if (!columns.has(r.source)) columns.set(r.source, 0);
    }
  }
  // Every injected helper goes one column after the closest class with a column that injects it (shortest chain wins).
  const relax = () => {
    let changed = false;
    for (const r of injections) {
      const from = columns.get(r.source);
      if (from === undefined || kindOf(r.source) === "model" || !isHelper(kindOf(r.target))) continue;
      const current = columns.get(r.target);
      if (current === undefined || from + 1 < current) {
        columns.set(r.target, from + 1);
        changed = true;
      }
    }
    return changed;
  };
  for (let i = 0; i < nodes.length && relax(); i++);
  // Interfaces of plain classes: the implementation follows its interface, or the interface precedes its implementation.
  const realizations = shown.filter(
    (r) => (r.kind === "implementation" || r.kind === "inheritance") && kindOf(r.source) === "other" && kindOf(r.target) === "other",
  );
  for (const r of realizations) {
    const parent = columns.get(r.target);
    const child = columns.get(r.source);
    if (parent !== undefined && (child === undefined || child <= parent)) columns.set(r.source, parent + 0.5);
  }
  for (const r of realizations) {
    const child = columns.get(r.source);
    if (child !== undefined && !columns.has(r.target)) columns.set(r.target, child - 0.5);
  }

  const isPlacedAsHelper = (n: LayoutInput) => !columns.has(n.id);
  const columnOf = (n: LayoutInput): number => columns.get(n.id)!;

  // The non-helper a helper belongs to: the node it was expanded from, else whoever holds it, else any neighbour.
  const anchorOf = (id: string, visited = new Set<string>()): string | null => {
    const n = byId.get(id);
    if (!n || visited.has(id)) return null;
    visited.add(id);
    if (!isPlacedAsHelper(n)) return id;
    const candidates = [
      ...(n.parent ? [n.parent] : []),
      ...shown.filter((r) => r.target === id && STRUCTURAL.has(r.kind)).map((r) => r.source),
      ...neighbours(id),
    ];
    for (const candidate of candidates) {
      const anchor = anchorOf(candidate, visited);
      if (anchor) return anchor;
    }
    return null;
  };

  const mains = nodes.filter((n) => !isPlacedAsHelper(n));
  const helpers = nodes.filter(isPlacedAsHelper);
  const anchors = new Map(helpers.map((h) => [h.id, anchorOf(h.id)]));
  const firstColumn = Math.min(0, ...mains.map(columnOf));
  const columnKey = (n: LayoutInput) => {
    if (!isPlacedAsHelper(n)) return columnOf(n);
    const anchor = anchors.get(n.id);
    return anchor ? columnOf(byId.get(anchor)!) : firstColumn;
  };

  const byColumn = new Map<number, LayoutInput[]>();
  for (const n of nodes) byColumn.set(columnKey(n), [...(byColumn.get(columnKey(n)) ?? []), n]);

  const result = new Map<string, Point>();
  const center = (id: string) => {
    const p = result.get(id)!;
    return p.y + byId.get(id)!.height / 2;
  };

  let x = 0;
  for (const key of [...byColumn.keys()].sort((a, b) => a - b)) {
    const members = byColumn.get(key)!;
    const columnMains = members.filter((n) => !isPlacedAsHelper(n));
    const columnHelpers = members.filter(isPlacedAsHelper);

    // Main nodes: as close as possible to the average height of their already placed neighbours.
    const desired = new Map(
      columnMains.map((n) => {
        const placed = neighbours(n.id).filter((id) => result.has(id));
        const y = placed.length > 0 ? placed.reduce((sum, id) => sum + center(id), 0) / placed.length - n.height / 2 : null;
        return [n.id, y] as const;
      }),
    );
    const ordered = [...columnMains].sort(
      (a, b) => (desired.get(a.id) ?? a.position.y) - (desired.get(b.id) ?? b.position.y),
    );
    let cursor = -Infinity;
    for (const n of ordered) {
      const y = Math.max(desired.get(n.id) ?? (cursor === -Infinity ? 0 : cursor), cursor);
      result.set(n.id, { x, y });
      cursor = y + n.height + ROW_GAP;
    }

    // Helpers: below the main nodes, grouped by the node they belong to (in that node's vertical order).
    const anchorY = (h: LayoutInput) => {
      const anchor = anchors.get(h.id);
      return anchor && result.has(anchor) ? result.get(anchor)!.y : Infinity;
    };
    const orderedHelpers = [...columnHelpers].sort(
      (a, b) => anchorY(a) - anchorY(b) || a.position.y - b.position.y || a.node.name.localeCompare(b.node.name),
    );
    if (cursor === -Infinity) cursor = 0;
    for (const h of orderedHelpers) {
      result.set(h.id, { x, y: cursor });
      cursor += h.height + ROW_GAP;
    }

    x += Math.max(...members.map((n) => n.width)) + COLUMN_GAP;
  }
  return result;
}
