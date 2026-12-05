import { describe, expect, it } from "vitest";
import { columnLayout, sideFor, type LayoutInput } from "./columnLayout";
import type { GraphNode, NodeKind, Relation } from "./protocol";

const graphNode = (id: string, kind: NodeKind, isInterface = false): GraphNode => ({
  id,
  kind,
  name: id,
  packageName: "app",
  isInterface,
  properties: [],
  functions: [],
  parameters: [],
  notFound: false,
});

const input = (id: string, kind: NodeKind, parent: string | null = null, isInterface = false): LayoutInput => ({
  id,
  node: graphNode(id, kind, isInterface),
  width: 200,
  height: 100,
  parent,
  position: { x: 0, y: 0 },
});

const rel = (source: string, target: string, kind: Relation["kind"]): Relation => ({ source, target, kind, label: null, multiplicity: null });

describe("columnLayout", () => {
  const nodes = [
    input("vm", "viewModel"),
    input("state", "model", "vm"),
    input("action", "model", "vm"),
    input("draft", "model", "state"),
    input("createPlan", "useCase", "vm", true),
    input("createPlanImpl", "useCase", "createPlan"),
    input("repo", "repositoryInterface", "createPlanImpl", true),
    input("repoImpl", "repositoryImpl", "repo"),
    input("page", "composablePage"),
    input("range", "model", "vm"),
    input("exit", "other", "vm", true),
  ];
  const relations = [
    rel("vm", "state", "composition"),
    rel("vm", "action", "dependency"),
    rel("state", "draft", "injection"),
    rel("vm", "createPlan", "injection"),
    rel("createPlanImpl", "createPlan", "implementation"),
    rel("createPlanImpl", "repo", "injection"),
    rel("repoImpl", "repo", "implementation"),
    rel("page", "state", "renders"),
    rel("vm", "range", "injection"),
    rel("vm", "exit", "injection"),
  ];
  const layout = columnLayout(nodes, relations);
  const x = (id: string) => layout.get(id)!.x;
  const y = (id: string) => layout.get(id)!.y;

  it("orders columns by clean-architecture depth", () => {
    expect(x("page")).toBeLessThan(x("vm"));
    expect(x("vm")).toBeLessThan(x("createPlan"));
    expect(x("createPlan")).toBeLessThan(x("createPlanImpl"));
    expect(x("createPlanImpl")).toBeLessThan(x("repo"));
    expect(x("repo")).toBeLessThan(x("repoImpl"));
  });

  it("puts helpers below the class they belong to, in its column", () => {
    for (const helper of ["state", "action", "draft"]) {
      expect(x(helper)).toBe(x("vm"));
      expect(y(helper)).toBeGreaterThan(y("vm"));
    }
  });

  it("puts helpers injected into a class in the next column, like other dependencies", () => {
    for (const injected of ["range", "exit"]) {
      expect(x(injected)).toBeGreaterThan(x("vm"));
      expect(x(injected)).toBeLessThan(x("repo"));
    }
  });

  it("aligns a node with the neighbours on its left", () => {
    expect(y("createPlan")).toBe(y("vm"));
    expect(y("repo")).toBe(y("createPlanImpl"));
  });

  it("never overlaps nodes of the same column", () => {
    const column = ["vm", "state", "action", "draft"].map(y).sort((a, b) => a - b);
    column.slice(1).forEach((value, i) => expect(value - column[i]).toBeGreaterThanOrEqual(100));
  });
});

describe("columnLayout without Android layers", () => {
  // A backend: a provider function builds the generator, which injects its collaborators; models hang from them.
  const nodes = [
    input("provider", "other"),
    input("generator", "other"),
    input("generatorApi", "other", null, true),
    input("writerApi", "other", null, true),
    input("prompts", "other"),
    input("client", "other"),
    input("http", "other"),
    input("config", "model"),
    input("recipe", "model"),
    input("loose", "other"),
  ];
  const relations = [
    rel("provider", "generator", "injection"),
    rel("generator", "generatorApi", "implementation"),
    rel("generator", "writerApi", "implementation"),
    rel("generator", "prompts", "injection"),
    rel("generator", "client", "injection"),
    rel("client", "http", "injection"),
    rel("provider", "config", "injection"),
    rel("prompts", "recipe", "dependency"),
  ];
  const layout = columnLayout(nodes, relations);
  const x = (id: string) => layout.get(id)!.x;
  const y = (id: string) => layout.get(id)!.y;

  it("puts what a class injects in the column after it", () => {
    expect(x("provider")).toBeLessThan(x("generator"));
    expect(x("generator")).toBeLessThan(x("prompts"));
    expect(x("prompts")).toBe(x("client"));
    expect(x("client")).toBeLessThan(x("http"));
  });

  it("puts an injected model in the column after the class injecting it", () => {
    expect(x("config")).toBe(x("generator"));
  });

  it("puts interfaces before the class implementing them", () => {
    expect(x("generatorApi")).toBeLessThan(x("generator"));
    expect(x("generatorApi")).toBeGreaterThan(x("provider"));
    expect(x("writerApi")).toBe(x("generatorApi"));
  });

  it("keeps models that are only used below the class they belong to", () => {
    expect(x("recipe")).toBe(x("prompts"));
    expect(y("recipe")).toBeGreaterThan(y("prompts"));
  });

  it("aligns an injected class with the class injecting it", () => {
    expect(y("http")).toBe(y("client"));
  });

  it("does not move unrelated classes out of the first column", () => {
    expect(x("loose")).toBe(x("provider"));
  });
});

describe("sideFor", () => {
  it("places deeper layers right, shallower left and helpers below", () => {
    const vm = graphNode("vm", "viewModel");
    expect(sideFor(vm, graphNode("u", "useCase"), "left")).toBe("right");
    expect(sideFor(vm, graphNode("p", "composablePage"), "right")).toBe("left");
    expect(sideFor(vm, graphNode("s", "model"), "right")).toBe("below");
    expect(sideFor(graphNode("i", "useCase", true), graphNode("impl", "useCase"), "right")).toBe("right");
    expect(sideFor(vm, graphNode("range", "model"), "right", true)).toBe("right");
  });
});
