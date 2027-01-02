#!/usr/bin/env node
// Writes every RemoteCompose document of the UI as JSON, then validates and compiles each one to `.rc`.
//
//   node build-docs.mjs <content dir> <parts.json> <json dir> <assets dir> <path to rc.mjs>
//
// Output: <json dir>/<name>.json (the sources, for reading and for `rc.mjs validate`),
//         <assets dir>/rc/<name>.rc (what the app loads) and <assets dir>/rc/index.json (sizes the host needs).
//
// Labels come from the content JSON and pictures from the art (`assets/rc/parts.json`), so a new structure, unit
// or mission needs no change here.
//
// What the JSON dialect allows shapes all of this:
// - Text is fixed when the document is compiled. Only numbers change at run time (`textFromFloat`).
// - Nothing can be added or removed at run time. A part is hidden by giving it a width or height of
//   `flag * size`, where the host sets the flag variable to 0 or 1.
// - Sizes are dp (`densityBehavior: 2`).
// Every variable is a named float the host sets; every tap is a named host action. See `MatchVariables` and
// `MatchActions` in this module for the other end.

import { execFile } from "node:child_process";
import { mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const [contentDir, partsFile, jsonDir, assetsDir, rcTool] = process.argv.slice(2);
if (!contentDir || !partsFile || !jsonDir || !assetsDir || !rcTool) {
  console.error("usage: build-docs.mjs <content dir> <parts.json> <json dir> <assets dir> <rc.mjs>");
  process.exit(2);
}

const read = (name) => JSON.parse(readFileSync(join(contentDir, name), "utf8"));
const parts = JSON.parse(readFileSync(partsFile, "utf8"));
const structures = read("structures.json").structures;
const units = read("units.json").units;
const difficulties = read("difficulty.json").difficulties;
const missions = readdirSync(join(contentDir, "missions"))
  .filter((f) => /^mission_\d+\.json$/.test(f))
  .sort()
  .map((f) => read(join("missions", f)));

// ---- Look ----------------------------------------------------------------------------------------------

const C = {
  bar: "#F2081526",
  card: "#FA102239",
  scrim: "#B0030A17",
  menu: "#56071526",
  button: "#FF1C3652",
  accent: "#FF1165C3",
  danger: "#FF9A3D24",
  dim: "#74071221",
  text: "#FFF4FAFF",
  soft: "#FFB0C5DC",
  amber: "#FFFFBC66",
  red: "#FFFF9348",
  cyan: "#FF55FFDA",
  ally: "#FF36ABFF",
  rival: "#FFFF902F",
};

/** Sizes the host also needs; written to index.json. All dp. */
const LAYOUT = {
  topBar: 40,
  bottomBar: 64,
  slotWidth: 60,
  slotGap: 4,
  barPadding: 4,
  cardWidth: 520,
  fabricatorCard: 124,
  /** The army panel without its units, which take a slot each. */
  armyBase: 208,
  sideCard: 340,
  actionWidth: 98,
  actionHeight: 60,
  hintWidth: 440,
  hintHeight: 34,
  netWidth: 180,
  netHeight: 142,
};

// ---- Building blocks -----------------------------------------------------------------------------------

const text = (value, size = 14, color = C.text, more = {}) => ({
  text: { value: String(value), fontSize: size, color, ...more },
});
const bold = (value, size = 14, color = C.text) => text(value, size, color, { fontWeight: 700 });

/** TextFromFloat flags: no padding in front of the number (4), round instead of cutting (512). */
const NUMBER_FLAGS = 4 | 512;

/** A whole number that follows the variable or expression [value]. */
const num = (value, size = 14, color = C.text) => ({
  text: { textFromFloat: { value, whole: 6, decimal: 0, flags: NUMBER_FLAGS }, fontSize: size, color },
});

const duration = (value,size) => ({
  text: { textFromFloat: { value, whole: 3, decimal: 1, flags: NUMBER_FLAGS }, fontSize: size, color: C.soft },
});

const gap = (width) => ({ spacer: { modifiers: [{ width }] } });
const vgap = (height) => ({ spacer: { modifiers: [{ height }] } });
const stretch = () => ({ spacer: { modifiers: [{ weight: 1 }] } });

const row = (children, more = {}) => ({
  row: { verticalAlignment: "center", ...more, children },
});
const column = (children, more = {}) => ({ column: { ...more, children } });

const CLIP_SQUARE = { clip: { type: "roundRect", radius: 0 } };

/** Shows [child] only while [flag] is 1, by collapsing its width. */
const showWide = (flag, width, height, child) => ({
  box: {
    modifiers: [{ width: `${flag} * ${width}` }, { height }, CLIP_SQUARE],
    horizontalAlignment: "start",
    verticalAlignment: "center",
    children: [child],
  },
});

/** Shows [child] only while [flag] is 1, by collapsing its height. */
const showTall = (flag, width, height, child, align = "start") => ({
  box: {
    modifiers: [{ width }, { height: `${flag} * ${height}` }, CLIP_SQUARE],
    horizontalAlignment: align,
    verticalAlignment: "center",
    children: [child],
  },
});


/** A still drawing from the art, [width] by [height] dp. */
const picture = (name, width, height = width) => ({
  canvas: {
    modifiers: [{ width }, { height }],
    commands: [
      { scale: { sx: `width / ${parts[name].width}`, sy: `height / ${parts[name].height}`, pivotX: 0, pivotY: 0 } },
      ...parts[name].commands,
    ],
  },
});

/**
 * A button that sends the host action [action] (with [value], if given). `sub` is what goes under the label.
 * `dim` is a flag that greys it out; `mark` is a flag that underlines it as the current choice.
 */
function button(label, action, { value, width = 120, height = 44, color = C.button, sub, dim, mark, size = 14, describe, glyph } = {}) {
  const lines = label ? [glyph ? row([symbol(glyph, size + 4), gap(7), bold(label, size)]) : bold(label, size)] : [];
  if (sub) lines.push(sub);
  const layers = [
    column([rule(width, 1, color === C.accent ? "#8863D8FF" : "#364D9BBF"), vgap(height - 3), rule(width, 2, "#40000812")]),
    column(lines, { horizontalAlignment: "center" }),
  ];
  if (mark) {
    layers.push(
      column(
        [
          vgap(height - 4),
          { box: { modifiers: [{ width: `${mark} * ${width}` }, { height: 4 }, { background: C.cyan }] } },
        ],
        { horizontalAlignment: "center" },
      ),
    );
  }
  if (dim) layers.push({ box: { modifiers: [{ width: `${dim} * ${width}` }, { height }, { background: C.dim }] } });
  const onClick = { type: "hostNamedAction", name: action };
  if (value !== undefined) onClick.value = String(value);
  return {
    box: {
      modifiers: [
        { width },
        { height },
        { clip: { type: "roundRect", radius: 4 } },
        { background: color },
        { semantics: { clickable: true, contentDescription: describe || label || action } },
        { onClick },
      ],
      horizontalAlignment: "center",
      verticalAlignment: "center",
      children: layers,
    },
  };
}

/** A document under construction. It collects the variables its parts use. */
class Doc {
  constructor(name, width, height) {
    this.name = name;
    this.width = width;
    this.height = height;
    this.vars = new Map();
  }

  /** Declares host variable [name] and returns the reference to use in the document. */
  v(name, initial = 0) {
    this.vars.set(name, initial);
    return `@${name}`;
  }

  json(root) {
    return {
      header: {
        apiLevel: 7,
        width: this.width,
        height: this.height,
        contentDescription: this.name,
        profiles: 513,
        orderedResources: true,
        densityBehavior: 2,
      },
      root: [
        {
          global: [
            { resources: { variables: [...this.vars].map(([k, value]) => ({ [k]: { value, export: true } })) } },
            root,
          ],
        },
      ],
    };
  }
}

const docs = [];
function add(doc, root) {
  docs.push({ name: doc.name, json: doc.json(root) });
}

/** A full-screen dimmed layer with a card of [children] in the middle. */
function dialog(doc, children, background = C.scrim) {
  add(doc, {
    box: {
      modifiers: ["fillMaxSize", { background }],
      horizontalAlignment: "center",
      verticalAlignment: "center",
      children: [
        {
          column: {
            modifiers: [{ clip: { type: "roundRect", radius: 6 } }, { background: C.card }, { padding: 20 }],
            horizontalAlignment: "center",
            children,
          },
        },
      ],
    },
  });
}

const pad2 = (n) => String(n).padStart(2, "0");
const upper = (s) => s.toUpperCase();
const allowed = (list, ids) => list.filter((x) => ids.includes(x.id));

// ---- In-match panels -----------------------------------------------------------------------------------

/** A bar [width] dp long, filled to the 0..1 variable [share]. */
const meter = (share, width, color) => ({
  box: {
    modifiers: [{ width }, { height: 9 }, { clip: { type: "roundRect", radius: 2 } }, { background: "#FF343D47" }],
    horizontalAlignment: "start",
    children: [
      { box: { modifiers: [{ width: `${share} * ${width}` }, { height: 9 }, { background: color }] } },
      row(Array.from({ length: 9 }, () => [gap(width / 10 - 1), rule(1, 9, "#77071526")]).flat()),
    ],
  },
});

function hud() {
  const d = new Doc("hud", 800, LAYOUT.topBar);
  const label = (s) => text(s, 10, C.soft);
  add(
    d,
    row(
      [
        gap(8),
        picture("ic_flux", 17),
        gap(5),
        {
          text: {
            ...num(d.v("flux"), 17, C.cyan).text,
            modifiers: [{ width: 53 }],
          },
        },
        gap(12),
        rule(1, 20, "#FF32485D"),
        gap(12),
        bold("YOU", 10, C.ally),
        gap(4),
        meter(d.v("coreA", 1), 70, C.ally),
        gap(5),
        num(d.v("coreAHp"), 11, C.soft),
        gap(12),
        bold("RIVAL", 10, C.rival),
        gap(4),
        meter(d.v("coreB", 1), 70, C.rival),
        gap(5),
        num(d.v("coreBHp"), 11, C.soft),
        gap(9),
        num(d.v("minutes"), 14),
        text(":", 14),
        num(d.v("tens"), 14),
        num(d.v("ones"), 14),
        gap(7),
        showWide(d.v("towing"), 60, 22, bold("TOWING", 10, C.amber)),
        showWide(d.v("cool"), 74, 30, row([bold("COOL  ", 10, C.cyan), num(d.v("lavaSeconds"), 12), label("s")])),
        showWide(d.v("hot"), 74, 30, row([bold("HOT  ", 10, C.red), num(d.v("lavaSeconds"), 12), label("s")])),
        showWide(d.v("surging"), 75, 30, row([label("SURGE +"), num(d.v("surge"), 12, C.amber), text("%", 11, C.amber)])),
        showWide(d.v("overload"), 78, 30, bold("CORES FAILING", 10, C.red)),
        stretch(),
        showWide(d.v("showFps"), 56, 30, row([num(d.v("fps"), 12, C.soft), text(" fps", 10, C.soft)])),
        // Game speed is a solo control: in co-op both phones must run at the same pace.
        showWide(
          d.v("solo", 1),
          50,
          30,
          row([
            button("", "speed", { width: 44, height: 30, describe: "speed", sub: row([num(d.v("speed", 1), 13), text("x", 13)]) }),
            gap(6),
          ]),
        ),
        button("PAUSE", "pause", { width: 64, height: 30, size: 11 }),
      ],
      { modifiers: ["fillMaxSize", { background: C.bar }, { padding: 5 }] },
    ),
  );
}

const bar = (children) =>
  row(children, {
    modifiers: ["fillMaxSize", { clip: { type: "roundRect", radius: 5 } }, { background: C.bar }, { padding: LAYOUT.barPadding }],
  });

/** What can be built in a mission: one slot each, in catalog order. */
const roles = {
  dart: "Sprint", drone: "Repair", ember: "Bomber",
  skimmer: "Rush", bulwark: "Tank", breaker: "Breach", wisp: "Fly", disruptor: "Jam", aegis: "Shield",
  barrier: "Block", sentinel: "Guard", scatter: "Splash", lance: "Snipe", drag_field: "Slow",
  interceptor: "Anti-air", fabricator: "Train", refinery: "Income",
};

const tactics = {
  dart: "Runs 50% faster inside hostile Drag Fields.",
  drone: "Repairs up to 16 HP on a nearby ally every 1.2s.",
  ember: "Bombs a turret for 24 damage every 2.4s in flight.",
  skimmer: "Fast ground runner. Send a group through gaps.",
  bulwark: "Slow and tough. Lead with it to draw fire.",
  breaker: "Hits blocking walls for 45 damage every second.",
  wisp: "Flies over walls. Watch for Interceptors.",
  disruptor: "Jams nearby turrets for 1.5s every 4s.",
  aegis: "Nearby allies take 40% less damage. Does not stack.",
  barrier: "Blocks ground routes. Breakers can tear it down.",
  sentinel: "Targets ground troops and ships. Upgrade for air.",
  scatter: "Splash damage hits groups on the ground.",
  lance: "Long-range shots against heavy ground troops.",
  drag_field: "Slows enemies so guns have more time to fire.",
  interceptor: "Targets flying troops and enemy ships.",
  fabricator: "Builds reserves. Tap it to change the troop type.",
  refinery: "Processes minerals into Flux for construction.",
};

const matchups = {
  dart: ["Drag Fields", "Scatter"],
  drone: ["Armored packs", "Focused fire"],
  ember: ["Ground batteries", "Interceptors"],
  skimmer: ["Open paths, slow guns", "Scatter, Drag Fields"],
  bulwark: ["Light fire, front lines", "Lance, stacked guns"],
  breaker: ["Walls, long detours", "Drag + Sentinels"],
  wisp: ["Walls, ground guns", "Interceptor, All-sky"],
  disruptor: ["Turret clusters", "Spread-out guns"],
  aegis: ["Sustained fire on allies", "Isolation, focus fire"],
  barrier: ["Ground rushes", "Breakers, Wisps"],
  sentinel: ["Singles, ships", "Swarms, early air"],
  scatter: ["Tight ground packs", "Air, spaced tanks"],
  lance: ["Tanks, Breakers", "Swarms, air"],
  drag_field: ["Fast ground troops", "Air, drilling in place"],
  interceptor: ["Wisps, ships", "Ground troops"],
  fabricator: ["Building reserves", "Exposed positions"],
  refinery: ["Ore-rich areas", "Long tow routes"],
};

function guideHeader(mode) {
  const tabs = ["units", "structures", "controls", "strategy"];
  return row([
    bold("FIELD GUIDE", 18), gap(20),
    ...tabs.flatMap((id) => [button(id.toUpperCase(), "guide", { value: id, width: 116, height: 38, size: 12, color: mode === id ? C.accent : C.bar }), gap(8)]),
    gap(10), button("BACK", "back", { width: 98, height: 38, size: 12 }),
  ]);
}

// Reuse the campaign guide's route and defense marker over the live terrain layout.
function strategyMap(m) {
  const svg = readFileSync(join(contentDir, "../docs/campaign", m.number + ".svg"), "utf8");
  const [, x, y, radius] = svg.match(/<circle cx="(\d+)" cy="(\d+)" r="(\d+)" fill="#47e6c5"/);
  const paths = [...svg.matchAll(/<polyline points="([^"]+)"/g)].map(match => "M" + match[1].split(" ").join(" L"));
  const map = landscape(m, 222, Math.round(222 * m.grid.length / m.grid[0].length));
  const stroke = (color, strokeWidth) => ({ paint: { ops: [{ color }, { style: "stroke" }, { strokeWidth }] } });
  map.canvas.commands.push(
    { scale: { sx: 1/16, sy: 1/16, pivotX: 0, pivotY: 0 } },
    stroke(C.rival, 7), { drawPath: { path: paths.join(" ") } },
    stroke(C.cyan, 6), { drawCircle: { cx: +x, cy: +y, radius: +radius } },
  );
  return map;
}

function strategyGuides() {
  const source = readFileSync(join(contentDir, "../docs/CAMPAIGN-GUIDE.md"), "utf8");
  const general = [
    ["PLAN", "Start strong", "refinery", [
      ["Opening budget", "With an empty base, buy a Refinery (80), a Fabricator (150) and a Sentinel (50). That leaves 20 Flux. Tow landed ore home for 60, or 120 for rich ore."],
      ["Pilot powers", "Tap Powers beside Army. Each pilot gets one charge every 90s. L3 opens. Flick the right stick to choose. R3 fires. Use Gravity on incoming waves or Shield under fire."],
      ["Two pilots", "Share one wallet and reserve. Agree who launches. One pilot builds and deploys while the other mines and watches rival production. Call out purchases."],
    ]],
    ["DEFEND", "Hold the lane", "sentinel", [
      ["Shape the route", "Overlap two guns on a bend. Extend a short wall from the rocks. Leave both armies a path and check the route dots after every build."],
      ["Ground waves", "Use Scatter on packs and Lance on armor. Drag slows Breakers but speeds up Darts. Focus fire to beat Menders. Spread guns against Disruptors."],
      ["Air and ore", "Wisps fly over walls. Embers bomb guns. Cover the direct line with Interceptors or level 3 Sentinels. Both can also guard ore from the enemy ship."],
    ]],
    ["ATTACK", "Send a wave", "bulwark", [
      ["Watch the first push", "Try 25% to test a lane. Save 50% or all for an opening. Bulwarks absorb fire. Skimmers can overtake them. Add Breakers for walls or Wisps for an open sky."],
      ["Time your powers", "Overdrive speeds a push or cancels Gravity. EMP jams up to three guns within three tiles of your troops. Pair it with a teammate’s Shield as the guns wake up."],
      ["Beat the clock", "Every three minutes, ore pays more and factories speed up. Both cores lose health after 15 minutes. If you are behind, press the attack."],
    ]],
  ];
  const pages = [...general.map(([label]) => label), ...missions.map(m => pad2(m.number))];
  for (const [i, label] of pages.entries()) {
    const d = new Doc("guide_strategy_" + label, 800, 360);
    const m = missions[i - general.length];
    const set = m ? Math.floor((m.number - 1) / 7) : 0;
    const visible = [...pages.slice(0, 3), ...pages.slice(3 + set * 7, 10 + set * 7)];
    const nav = row([
      button("<", "guide", { value: "strategy_" + pad2(((set + 2) % 3) * 7 + 1), width: 40, height: 36, describe: "Previous set" }), gap(6),
      ...visible.flatMap(page => [
      button(page, "guide", { value: "strategy_" + page, width: page.length > 2 ? 78 : 50,
        height: 36, size: 12, color: page === label ? C.accent : C.button }), gap(6),
    ]),
      button(">", "guide", { value: "strategy_" + pad2(((set + 1) % 3) * 7 + 1), width: 40, height: 36, describe: "Next set" }),
    ]);
    const title = m ? m.name : general[i][1];
    const intro = m ? [
      strategyMap(m), vgap(6), text("Orange line   /   Ground route", 11, C.amber),
      text("Teal ring   /   Defend here", 11, C.cyan),
    ] : [picture(general[i][2], 112), vgap(8), text("Use arrows to browse all 3 sets.", 12, C.soft)];
    const sections = m ? source.split("## " + m.number + " · " + title)[1].split("\n## ")[0]
      .split("\n").filter(line => line.startsWith("**")).map(line => {
        const [, heading, body] = line.split("**");
        const tip = body.startsWith(" — ") ? body.slice(3) : heading + body;
        return [heading, tip[0].toUpperCase() + tip.slice(1)];
      }) : general[i][3];
    if (sections.length !== 3) throw Error("Missing guide sections for " + title);
    const notes = sections.flatMap(([heading, body], index) => [
      ...(index ? [vgap(7)] : []),
      bold(upper(heading), 11, index === 2 ? C.amber : C.cyan), vgap(2),
      text(body, 12, C.text, { modifiers: [{ width: 504 }] }),
    ]);
    add(d, fullScreen([
      guideHeader("strategy"), vgap(8), nav, vgap(10),
      row([
        column([bold(title, 19), vgap(10), ...intro], { horizontalAlignment: "center", modifiers: [{width: 228}] }),
        gap(18), column(notes, {modifiers: [{width: 508}]}),
      ], { modifiers: [{ height: 236 }] }),
    ], "#FA061121"));
  }
}

function fieldGuide(mode) {
  const d = new Doc('guide_' + mode, 800, 360);
  const head = guideHeader(mode);
  const controls = [
    ["skimmer", "Fly", "Drag on the left. Return to center or lift to stop.", "Steering cancels pending build destinations."],
    ["barrier", "Build", "Pick a structure and tap a tile. Drag to queue more.", "RT builds under you. LT upgrades the tile."],
    ["ic_grab", "Collect ore", "Fly within 1.2 tiles of landed ore.", "Both sides pull ore in over half a second."],
    ["refinery", "Deliver", "Tow ore to a friendly refinery to unload automatically.", "Then fly back for another load."],
    ["fabricator", "Train", "Tap a Fabricator or use Interact over it.", "Cycle with LB / RB. Interact again to confirm."],
    ["bulwark", "Launch", "Open ARMY to choose troops from reserve.", "Cycle with LB / RB. Press Army again to send."],
  ];
  if (mode !== "controls") {
    const items = mode === "structures" ? structures : units;
    const focus = items.map((_, i) => d.v("inspect_" + i, i === 0 ? 1 : 0));
    const tabs = items.flatMap(({name}, i) => [
      button(name, "inspect_guide", {value:i, width:164, height:27, size:13, mark:focus[i]}), vgap(3),
    ]);
    const specimens = items.map(({id}, i) =>
      showWide(focus[i], 240, 240, row([gap(43),picture(id,154)])));
    const cards = items.map((item, i) => {
      const {id,name} = item;
      const info = mode === "structures" ? item.tiers[0].cost + " Flux" :
        item.hp + " HP    " + item.impact + " HIT    " + item.production + "s";
      const note = (value) => text(value, 13, C.text, {modifiers:[{width:278}]});
      return showWide(focus[i], 316, 266, column([
        bold(name,22), vgap(3), bold(roles[id],13,C.cyan), vgap(9), bold(info,14,C.amber),
        vgap(14),note(tactics[id]),vgap(14),bold("GOOD AGAINST",11,C.cyan),vgap(3),note(matchups[id][0]),
        vgap(12),bold("WEAK AGAINST",11,C.amber),vgap(3),note(matchups[id][1]),
      ],{modifiers:[{width:316},{height:266},{background:"#EA0B1D31"},{padding:14}]}));
    });
    add(d,fullScreen([head,vgap(10),row([column(tabs),row(specimens),row(cards)])],"#46061121"));
    return;
  }
  const card = ([id,name,tip,detail]) => row([picture(id,44),gap(8),
    column([bold(name,14,C.cyan),vgap(2),text(tip,10),vgap(3),text(detail,10,C.soft)])],
    {modifiers:[{width:372},{height:82},{background:C.card},{padding:8}]});
  const rows = [];
  for (let i=0;i<controls.length;i+=2) rows.push(vgap(8),row([card(controls[i]),gap(8),card(controls[i+1])]));
  add(d, fullScreen([head,...rows],"#77061121"));

}

function palette(m) {
  const list = allowed(structures, m.structures);
  const d = new Doc(`palette_${pad2(m.number)}`, list.length * (LAYOUT.slotWidth + LAYOUT.slotGap) + 2 * LAYOUT.barPadding, LAYOUT.bottomBar);
  add(
    d,
    bar(
      list.flatMap((s) => [
        button("", "pick", {
          value: s.id,
          width: LAYOUT.slotWidth,
          height: 56,
          describe: s.name,
          sub: column([picture(s.id, 19), bold(s.name, 9), text(roles[s.id], 9, C.soft), num(String(s.tiers[0].cost), 11, C.cyan)], { horizontalAlignment: "center" }),
          dim: d.v(`dim_${s.id}`),
          mark: d.v(`build_${s.id}`),
        }),
        gap(LAYOUT.slotGap),
      ]),
    ),
  );
}

/** The card of a selected structure: its state, its next level, its refund, and what a fabricator makes. */
function structureCard(s) {
  const fabricator = s.kind === "fabricator";
  const d = new Doc(`card_${s.id}`, LAYOUT.cardWidth, fabricator ? LAYOUT.fabricatorCard : LAYOUT.bottomBar);
  const mine = d.v("mine", 1);
  const upgrade = (level) =>
    showWide(
      `${mine} * ${d.v(`next${level}`)}`,
      142,
      56,
      button("", "upgrade", {
        width: 138,
        height: 56,
        color: C.accent,
        describe: `Upgrade to ${s.tiers[level].name}`,
        dim: d.v("dimUpgrade"),
        sub: row([
          picture("ic_upgrade", 22),
          gap(7),
          column([bold(s.tiers[level].name, 12), row([num(d.v("upgradeCost"), 13, C.cyan), text(" flux", 10, C.soft)])]),
        ]),
      }),
    );
  const main = row([
    gap(4),
    picture(s.id, 44),
    gap(8),
    column(
      [
        bold(upper(s.name), 14),
        row([text("LEVEL ", 10, C.soft), num(d.v("level", 1), 12), text("   HP ", 10, C.soft), num(d.v("hp"), 12)]),
        showTall(`(1 - ${mine})`, 130, 14, text("RIVAL'S", 10, C.rival)),
      ],
      { modifiers: [{ width: 152 }] },
    ),
    stretch(),
    upgrade(1),
    upgrade(2),
    showWide(
      mine,
      98,
      56,
      button("", "recycle", {
        width: 94,
        height: 56,
        color: C.danger,
        describe: "Recycle",
        sub: row([picture("ic_recycle", 22), gap(6), column([bold("Recycle", 11), row([text("+", 12, C.cyan), num(d.v("refund"), 13, C.cyan)])])]),
      }),
    ),
    button("Close", "deselect", { size: 10, width: 40, height: 56, describe: "Close" }),
  ]);
  if (!fabricator) return add(d, bar([main]));
  const products = units.map((u) =>
    showWide(
      d.v(`can_${u.id}`),
      80,
      54,
      button("", "produce", {
        value: u.id,
        width: 76,
        height: 54,
        describe: u.name,
        mark: d.v("makes_" + u.id),
        color: C.button,
        sub: row([picture(u.id, 23), column([text(u.name, 9), text(roles[u.id], 9, C.cyan), row([duration(d.v("duration_"+u.id),10), text("s",10,C.soft)])])]),
      }),
    ),
  );
  add(
    d,
    column([showTall(mine, LAYOUT.cardWidth - 8, 58, row(products)), { row: { verticalAlignment: "center", children: main.row.children } }], {
      modifiers: ["fillMaxSize", { clip: { type: "roundRect", radius: 5 } }, { background: C.bar }, { padding: LAYOUT.barPadding }],
    }),
  );
}

/** Picking what to launch: tap a unit to leave it out, then a share of what is in reserve. */
function army(m) {
  const d = new Doc(`army_${pad2(m.number)}`, LAYOUT.armyBase + allowed(units, m.units).length * (LAYOUT.slotWidth + LAYOUT.slotGap), LAYOUT.bottomBar);
  const share = (label, value, color) =>
    button(label, "deploy", { value, mark:d.v("part" + value), width: 48, height: 56, size: 12, color, describe: `Launch ${label}` });
  add(
    d,
    bar([
      ...allowed(units, m.units).flatMap((u) => [
        button("", "include", {
          value: u.id,
          width: LAYOUT.slotWidth,
          height: 56,
          describe: u.name,
          mark: d.v(`takes_${u.id}`, 1),
          sub: column([picture(u.id, 19), bold(u.name, 9), text(roles[u.id], 9, C.soft), num(d.v(`has_${u.id}`), 11, C.cyan)], { horizontalAlignment: "center" }),
        }),
        gap(4),
      ]),
      stretch(),
      share("25%", 25, C.button),
      gap(4),
      share("50%", 50, C.button),
      gap(4),
      share("ALL", 100, C.button),
      gap(4),
      button("Close", "army", { size: 10, width: 36, height: 56, describe: "Close" }),
    ]),
  );
}

/** The big thumb buttons. The host shows the one that makes sense where the ship is. */
const ACTIONS = { switch: "SWITCH", build: "BUILD HERE" };

function thumbButton(name, label, icon, color, extra) {
  const d = new Doc(name, LAYOUT.actionWidth, LAYOUT.actionHeight);
  add(
    d,
    button("", name, {
      width: LAYOUT.actionWidth,
      height: LAYOUT.actionHeight,
      color,
      describe: label,
      sub: column([row([picture(icon, 24), gap(4), column([bold(label, 10), ...(extra ? [extra(d)] : [])])]),
        ...(name === "switch" ? [] : ["A","B","Menu","X","Y"].map((k,i) =>
          showTall(d.v("key_" + i), 86, 15, bold(name === "build" ? "RT / R2" : k, 11, C.amber))))],
        {horizontalAlignment:"center"}),
    }),
  );
}

/** Short messages shown above the bottom bar. The host picks one by name; most are refusals by the simulation. */
const HINTS = {
  ally_overdrive: "Overdrive   /   Your troops move 30% faster for 8s",
  ally_shield: "Shield   /   Your troops take 30% less turret damage for 7s",
  ally_gravity: "Gravity   /   Rival troops slow by 30% for 6s",
  ally_emp: "EMP   /   Up to three rival guns jammed for 3s",
  rival_overdrive: "Rival Overdrive   /   Use Gravity to cancel the speed boost",
  rival_shield: "Rival Shield   /   Incoming troops resist fire for 7s",
  rival_gravity: "Rival Gravity   /   Overdrive cancels the slowdown",
  rival_emp: "Rival EMP   /   Up to three of your guns are jammed for 3s",
  charging: "Power recharging. Check the countdown beside Army.",
  already_active: "A teammate already activated that power.",
  need_emp: "EMP needs an active enemy gun within 3 tiles of your troops.",
  need_gravity: "Wait for a rival wave before using Gravity.",
  need_overdrive: "Deploy troops before using Overdrive.",
  need_shield: "Deploy troops before using Shield.",
  ship_down: "Your ship is being rebuilt",
  not_available: "Not available in this mission",
  bad_tile: "You cannot build there",
  occupied: "Something already stands there",
  units_in_way: "Units are in the way",
  too_far: "Fly closer",
  keep_out: "Too close to the rival's core",
  not_enough_flux: "Not enough Flux. Tow minerals to a refinery",
  would_block_route: "That would seal the route. Leave the swarm a way through",
  max_tier: "Already at the top level",
  nothing_near: "Nothing in reach",
  not_in_reserve: "No units in reserve yet. Fabricators fill it",
  field_full: "The field is full. Wait for units to land",
  incoming: "Rival swarm launched",
  surge: "Flux surge: minerals pay more and fabricators run faster",
  overload: "Both cores are overloading. Finish it",
  stall: "Waiting for your partner's phone",
  build_mode: "Tap a tile or use BUILD HERE under your ship",
  no_structure: "Fly over a friendly structure to upgrade",
  pad_build: "LB / RB to choose. Press RT / R2 to build here",
  first_ore: "Fly near landed ore to pick it up automatically",
  first_tow: "Tow it to your refinery",
  first_reserve: "Open ARMY to send your reserves",
};

function orders(mode) {
  const d = new Doc("pad_" + mode, LAYOUT.hintWidth, LAYOUT.hintHeight);
  const key = action => row(["A","B","Menu","X","Y"].map((k,i) =>
    showWide(d.v(action + "_" + i), 31, 20, bold(k, 12, C.amber))));
  const back = row([key("BACK"),text("Cancel",11,C.soft)]);
  const cycle = bold("LB / RB", 11, C.cyan);
  const tips = {
    skimmer:"Fast in gaps, weak to splash", bulwark:"Soaks hits, slow to advance",
    breaker:"Breaks walls, exposed to guns", wisp:"Flies past walls, fears flak",
    disruptor:"Jams guns, needs cover", aegis:"Shields allies, weak alone",
  };
  let content;
  if (mode === "deploy") {
    content = row([cycle,gap(12),num(d.v("share"),15,C.cyan),bold("%",13,C.cyan),gap(18),
      key("ARMY"),bold("Deploy  ",13),num(d.v("sending"),15,C.amber),gap(18),back]);
  } else if (mode === "factory") {
    content = row([cycle,gap(8),...units.map(u => showWide(d.v("draft_"+u.id),184,32,
      column([row([bold(u.name,12,C.cyan),gap(8),duration(d.v("seconds"),12),text("s",11)]),text(tips[u.id] || roles[u.id],10,C.soft)]))),
      key("INTERACT"),bold("Make",11),gap(8),back]);
  } else {
    content = row([key("INTERACT"),
      showWide(d.v("production"),77,20,bold("Production",11)),
      showWide(d.v("inspect"),58,20,bold("Inspect",11)),
      showWide(d.v("relayHere"),56,20,bold("Switch",11)),
      showWide(d.v("buildMenu"),62,20,bold("Build list",11)),
      gap(14),showWide(d.v("canLevel"),190,22,row([bold("LT / L2",11,C.cyan),text("   Level ",11),num(d.v("hereLevel"),12),text("    ",11),num(d.v("hereCost"),12,C.amber),text(" Flux",11)])),
      showWide(d.v("hereMax"),110,20,bold("Max level",11,C.soft)),
      showWide(d.v("emptyTile"),190,20,row([cycle,text("   Select    ",11),bold("RT / R2",11,C.cyan),text("   Build",11)])),
      gap(12),key("ARMY"),bold("Army",11)]);
  }
  add(d,{box:{modifiers:["fillMaxSize",{background:C.bar}],horizontalAlignment:"center",verticalAlignment:"center",children:[content]}});
}

function hint(id, message) {
  add(new Doc(`hint_${id}`, LAYOUT.hintWidth, LAYOUT.hintHeight), {
    box: {
      modifiers: ["fillMaxSize", { clip: { type: "roundRect", radius: 5 } }, { background: C.bar }],
      horizontalAlignment: "center",
      verticalAlignment: "center",
      children: [text(message, 13)],
    },
  });
}

// ---- Screens -------------------------------------------------------------------------------------------

const fullScreen = (children, background = C.menu) =>
  column(children, {
    modifiers: ["fillMaxSize", { background }, { padding: 14 }],
    horizontalAlignment: "center",
    verticalAlignment: "center",
  });

/** The illustration sits behind the document, leaving the controls fully RemoteCompose. */
function title() {
  const d = new Doc("title", 800, 360);
  const tile = (name, action, glyph, width, color, sub) => button(name, action, {
    width, height: 52, color, glyph, size: 14, sub: column([vgap(3), text(sub, 11, "#FFDFEEFF")]),
  });
  add(d, column([
    picture("logo", 302, 90),
    row([rule(46, 1, C.amber), gap(12), bold("F O R G E", 11, C.amber), gap(12), rule(46, 1, C.amber)]),
    vgap(16),
    row([tile("PLAY SOLO", "play", "play", 150, "#FF1261BE", "Campaign"),
      gap(8), tile("TWO PILOTS", "shared", "pair", 150, "#FF11665E", "One screen")]),
    vgap(8),
    row([button("HOST", "host", {glyph:"host", width:96, height:42, size:12}),
      gap(7), button("JOIN", "join", {glyph:"join", width:96, height:42, size:12}),
      gap(7), button("WATCH", "watch", {glyph:"screen", width:102, height:42, size:12})]),
    vgap(9), text("Wi-Fi   2-3 players       /       Bluetooth   2 players", 11, C.soft),
    vgap(13), rule(308,1,"#704D7891"), vgap(10),
    row([button("FIELD GUIDE", "guide", {value:"units", glyph:"book", width:150, height:39, size:12, color:"#D00D2037"}),
      gap(8),button("SETTINGS", "settings", {glyph:"settings", width:150, height:39, size:12, color:"#D00D2037"})]),
    showTall(d.v("pad"),308,24,bold("Stick   Move       R3   Select       L3   Back",11,C.cyan),"center"),
  ], {horizontalAlignment:"center",verticalAlignment:"center",modifiers:[{width:362},"fillMaxHeight"]}));
}

const rule = (width, height, background) => ({ box: { modifiers: [{ width }, { height }, { background }] } });

// Simple silhouettes for the primary menu actions, on a 24-unit canvas.
const icons = {
  pair: "M1,18 L7,5 L13,18 L7,15 Z M12,9 L16,2 L23,16 L16,13 L15,15 Z",
  screen: "M1,3 L23,3 L23,18 L14,18 L14,20 L18,20 L18,22 L6,22 L6,20 L10,20 L10,18 L1,18 Z M3,5 L3,16 L21,16 L21,5 Z M9,7 L16,10.5 L9,14 Z",
  book: "M1,4 L7,4 L11,6 L11,21 L7,19 L1,19 Z M13,6 L17,4 L23,4 L23,19 L17,19 L13,21 Z",
  flight: "M12,1 L23,22 L12,17 L1,22 Z",
  overdrive: "M1,4 L6,4 L12,12 L6,20 L1,20 L7,12 Z M11,4 L16,4 L22,12 L16,20 L11,20 L17,12 Z",
  shield: "M12,1 L22,5 L20,15 L12,23 L4,15 L2,5 Z M12,4 L5,7 L7,14 L12,19 L17,14 L19,7 Z",
  gravity: "M1,7 L5,7 L9,12 L5,17 L1,17 L5,12 Z M23,7 L19,7 L15,12 L19,17 L23,17 L19,12 Z M7,1 L17,1 L12,7 Z M7,23 L17,23 L12,17 Z",
  emp: "M13,1 L20,1 L14,9 L21,9 L6,23 L10,14 L3,14 Z",

  play: "M5,2 L22,12 L5,22 Z",
  host: "M10,3 L14,3 L14,10 L21,10 L21,14 L14,14 L14,21 L10,21 L10,14 L3,14 L3,10 L10,10 Z",
  join: "M2,10 L11,10 L8,7 L10,5 L17,12 L10,19 L8,17 L11,14 L2,14 Z M15,3 L22,3 L22,21 L15,21 L15,18 L19,18 L19,6 L15,6 Z",
  settings: "M2,6 L6,6 L6,3 L10,3 L10,6 L22,6 L22,9 L10,9 L10,12 L6,12 L6,9 L2,9 Z M2,15 L14,15 L14,12 L18,12 L18,15 L22,15 L22,18 L18,18 L18,21 L14,21 L14,18 L2,18 Z",
};
const symbol = (name, size, tint = C.text) => ({
  canvas: {
    modifiers: [{ width: size }, { height: size }],
    commands: [
      { scale: { sx: "width / 24", sy: "height / 24", pivotX: 0, pivotY: 0 } },
      { paint: { ops: [{ color: tint }, { style: "fill" }] } },
      { drawPath: { path: icons[name] } },
    ],
  },
});

/** Build the little prints from the actual map. Only solid terrain, crossings and bases are inked. */
function landscape(m, width = 134, height = 52) {
  const colors = ["#AE6947", "#50866A", "#759DB6", "#92A658", "#68B6C1", "#8B80C6", "#9963BE"];
  const color = colors[(m.number - 1) % colors.length];
  const commands = [{ scale: { sx: "width / " + m.grid[0].length, sy: "height / " + m.grid.length, pivotX: 0, pivotY: 0 } }];
  for (const [match, ink] of [[/#+/g, color], [/=+/g, "#040C18"], [/[12]+/g, "#CCB68E"], [/A+/g, "#41BEFF"], [/B+/g, "#FFA02C"], [/P/g, "#C67CFF"], [/Q/g, "#FFD236"], [/~+/g, "#FF5034"], [/R/g, "#28DFDA"]]) {
    let path = "";
    m.grid.forEach((line, y) => {
      for (const run of line.matchAll(match)) {
        const x = run.index, end = x + run[0].length;
        path += `M${x},${y} L${end},${y} L${end},${y+1.06} L${x},${y+1.06} Z `;
      }
    });
    if (path) commands.push({ paint: { ops: [{ color: ink }, { style: "fill" }] } }, { drawPath: { path: path.trim() } });
  }
  return { canvas: { modifiers: [{ width }, { height }, { background: "#0B192A" }], commands } };
}

const sets = ["First Light", "Rift Circuit", "Ashen Stars"];
function missionSelect(set) {
  const d = new Doc("missions_" + (set + 1), 800, 360);
  const group = missions.slice(set * 7, set * 7 + 7);
  const rows = [];
  for (let i = 0; i < group.length; i += 4) {
    const cells = group.slice(i, i + 4).flatMap((m) => [
      button("", "mission", {
        describe: m.name,
        value: m.number,
        width: 152,
        height: 106,
        dim: d.v(`lock_${m.number}`),
        sub: column([
          row([bold(pad2(m.number), 11, C.amber), gap(6), bold(m.name, 12)]),
          vgap(6),
          landscape(m),
          vgap(3),
          row([
            showWide(d.v(`lock_${m.number}`), 41, 13, bold("LOCKED", 9, C.soft)),
            showWide(`(1 - ${d.v(`lock_${m.number}`)}) * (1 - min(1, ${d.v(`won_${m.number}`)}))`, 51, 13, bold("AVAILABLE", 9, C.cyan)),
            ...difficulties.map((x, k) =>
              showWide(`max(0, min(1, ${d.v(`won_${m.number}`)} - ${k}))`, 44, 13, text(upper(x.name), 9, C.cyan))),
          ]),
        ], { horizontalAlignment: "center" }),
      }),
      gap(8),
    ]);
    rows.push(row(cells), vgap(8));
  }
  add(d, fullScreen([
    row(sets.flatMap((name, i) => [button((i + 1) + "   /   " + upper(name), "chapter", {
      value: i + 1, width: 202, height: 37, size: 13, color: i === set ? C.accent : C.bar,
    }), gap(8)])),
    vgap(10),
    ...rows,
    row([button("BACK", "back", { width: 130, height: 38, size: 12 }), gap(10), button("SETTINGS", "settings", { width: 130, height: 38, size: 12 })]),
  ]));
}

const sideCard = (children) =>
  column(children, { modifiers: ["fillMaxSize", { background: "#BE081426" }, { padding: 14 }], verticalAlignment: "center" });
const inner = LAYOUT.sideCard - 28;

/** A row of buttons to pick a difficulty. */
const difficultyChoice = (d, dim) =>
  row(
    difficulties.flatMap((x) => [
      button(upper(x.name), "difficulty", {
        value: x.id,
        width: Math.floor((inner - 12) / 3),
        height: 38,
        size: 11,
        mark: d.v(`difficulty_${x.id}`),
        dim,
      }),
      gap(6),
    ]),
  );

/** What each difficulty changes, said out loud: the rival otherwise plays by the player's rules. */
const difficultyNotes = (d, key, scale = 1) =>
  difficulties.map((x) =>
    showTall(d.v(`difficulty_${x.id}`), inner, 16, text(`Rival income ${Math.round(x[key] * scale * 100)}% of yours, orders every ${x.decision} s`, 11, C.soft)),
  );

function briefing(m) {
  const d = new Doc(`briefing_${pad2(m.number)}`, LAYOUT.sideCard, 360);
  const before = missions.filter((x) => x.number < m.number);
  const fresh = [
    ...allowed(structures, m.structures).filter((s) => !before.some((x) => x.structures.includes(s.id))),
    ...allowed(units, m.units).filter((u) => !before.some((x) => x.units.includes(u.id))),
  ];
  add(
    d,
    sideCard([
      row([bold(`MISSION ${pad2(m.number)}`, 11, C.ally), gap(10), rule(1, 12, C.soft), gap(10), text("RIVAL  ", 11, C.soft), bold(upper(m.rival.name), 11, C.rival)]),
      vgap(4),
      bold(m.name, 24),
      vgap(6),
      // Keep shared mission data byte-identical for co-op.
      ...m.briefing.map((line) => text(line.replace(" Use GRAB if auto-grab is off.", " Pickup is automatic."), 12, C.text, { modifiers: [{ width: inner }] })),
      vgap(8),
      ...(fresh.length
        ? [
            bold("NEW THIS MISSION", 10, C.cyan),
            vgap(4),
            row(fresh.flatMap((x) => [
              column([picture(x.id, 34), text(x.name, 10, C.soft)], {
                modifiers: [{ width: 70 }, { height: 52 }, { background: "#FF0A1A2C" }],
                horizontalAlignment: "center",
                verticalAlignment: "center",
              }),
              gap(6),
            ])),
            vgap(8),
          ]
        : []),
      difficultyChoice(d),
      vgap(4),
      ...difficultyNotes(d, "income", m.rival.income ?? 1),
      vgap(10),
      row([button("BACK", "back", { width: 76, size: 12 }), gap(6),
        button("STRATEGY", "guide", { value: "current", width: 108, size: 12 }), gap(6),
        button("START", "start", { width: inner - 196, size: 12, color: C.accent, glyph: "play" })]),
    ]),
  );
}

/** The two-phone lobby. The host picks mission and difficulty (`guest` greys them out for the joiner). */
function lobbyCoop() {
  const d = new Doc("lobby_coop", LAYOUT.sideCard, 360);
  const guest = d.v("guest");
  const readiness = (label, flag, color) =>
    row([
      text(label, 12, color),
      showWide(flag, 60, 16, bold("READY", 12, C.cyan)),
      showWide(`(1 - ${flag})`, 80, 16, text("choosing", 12, C.soft)),
    ]);
  const meReady = d.v("meReady");
  add(
    d,
    sideCard([
      row([bold("CO-OP LOBBY", 19), stretch(), text("PING ", 10, C.soft), num(d.v("rtt"), 12), text(" ms", 10, C.soft)], {
        modifiers: [{ width: inner }],
      }),
      text("Shared Flux, reserve and core. Agree who launches.", 11, C.soft),
      vgap(8),
      row([
        button("<", "mission_prev", { width: 44, height: 38, dim: guest }),
        gap(12),
        bold("MISSION ", 14, C.soft),
        num(d.v("mission", 1), 22),
        gap(12),
        button(">", "mission_next", { width: 44, height: 38, dim: guest }),
      ]),
      ...missions.map((m) => showTall(d.v(`is_${m.number}`), inner, 18, text(sets[Math.floor((m.number - 1) / 7)] + "  /  " + m.name, 13, C.amber))),
      vgap(8),
      difficultyChoice(d, guest),
      vgap(4),
      vgap(4),
      row([bold("PILOT ",12,C.ally),num(d.v("pilot",1),14,C.ally),gap(12),readiness("YOU  ", meReady, C.ally)]),
      row([bold("READY   ",12,C.soft),num(d.v("readyCount"),14,C.cyan),text(" / ",14),num(d.v("players",2),14),gap(8),text("All pilots must be ready",11,C.soft)]),
      vgap(10),
      row([
        button("LEAVE", "leave", { width: 76, size: 12, color: C.danger }), gap(6),
        button("STRATEGY", "guide", { value: "current", width: 108, size: 12 }), gap(6),
        button("READY", "ready_toggle", { width: inner - 196, size: 12, color: C.accent, mark: meReady }),
      ]),
    ]),
  );
}

/** Full-screen messages while two phones find each other, and when that fails. */
function connecting() {
  const bay = (doc,children) => add(doc,column([column(children,{
    modifiers:[{background:C.card},{padding:16}],
  })],{modifiers:["fillMaxSize",{padding:24}],verticalAlignment:"center"}));
  bay(new Doc("connect_host", 800, 360), [
    bold("HOSTING A GAME", 24),
    vgap(10),
    text("Waiting for the other pilots to join.", 13),
    text("Choose the same connection on both phones.", 12, C.soft),
    vgap(16),
    button("CANCEL", "leave", { width: 140 }),
  ]);
  const join = new Doc("connect_join", 800, 360);
  bay(join, [
    bold("LOOKING FOR A HOST", 24),
    vgap(10),
    text("Ask your partner to tap Host game on their phone.", 13),
    row([text("Connection attempts: ", 12, C.soft), num(join.v("tried"), 12, C.soft)]),
    vgap(16),
    button("CANCEL", "leave", { width: 140 }),
  ]);
  const lost = new Doc("reconnect", 800, 360);
  dialog(lost, [
    bold("CONNECTION LOST", 24, C.red),
    vgap(10),
    text("Trying to reach your partner's phone.", 13),
    row([num(lost.v("reconnectSecs"), 14, C.amber), text(" s before the game ends", 12, C.soft)]),
    vgap(16),
    button("QUIT", "leave", { width: 140, color: C.danger }),
  ]);
}

const NOTICES = {
  content: ["DIFFERENT GAME DATA", "The two phones have different game data. Update both and try again."],
  app: ["DIFFERENT VERSIONS", "The two phones run different versions of the game. Update both and try again."],
  protocol: ["DIFFERENT VERSIONS", "The two phones cannot talk to each other. Update both and try again."],
  left: ["PARTNER LEFT", "Your partner left the game."],
  lost: ["CONNECTION LOST", "The other phone could not be reached again."],
  bluetooth: ["BLUETOOTH NEEDED", "Turn Bluetooth on and allow Nearby devices for Siegeweave, then try again."],
  error: ["SOMETHING WENT WRONG", "The connection broke in a way it should not. Please try again."],
};

function notice(id, [title, message]) {
  dialog(new Doc(`notice_${id}`, 800, 360), [
    bold(title, 22, C.red),
    vgap(10),
    text(message, 13),
    vgap(16),
    button("OK", "ok", { width: 140, color: C.accent }),
  ]);
}

/** Debug overlay for co-op: latency, how far ahead the partner's input is, stalls and desyncs. */
function netStats() {
  const d = new Doc("net_stats", LAYOUT.netWidth, LAYOUT.netHeight);
  const line = (label, ...values) => row([text(label, 10, C.soft), ...values]);
  const n = (name) => num(d.v(name), 11);
  add(
    d,
    column(
      [
        line("PING ", n("rtt"), text(" ms   mean ", 10, C.soft), n("rttMean")),
        line("WORST ", n("rttWorst"), text(" ms   n ", 10, C.soft), n("rttSamples")),
        line("TX ", n("txRate"), text(" msg/s   ", 10, C.soft), n("txBytes"), text(" B/s", 10, C.soft)),
        line("RX ", n("rxRate"), text(" msg/s   ", 10, C.soft), n("rxBytes"), text(" B/s", 10, C.soft)),
        line("QUEUE ", n("queue"), text("   DELAY ", 10, C.soft), n("window"), text(" ticks", 10, C.soft)),
        line("INPUT LEAD ", n("lead"), text(" ticks", 10, C.soft)),
        line("STALLS ", n("stalls"), text("   ms ", 10, C.soft), n("stallMillis")),
        line("DESYNCS ", n("desyncs"), text("   RESYNCS ", 10, C.soft), n("resyncs")),
      ],
      { modifiers: ["fillMaxSize", { clip: { type: "roundRect", radius: 4 } }, { background: C.bar }, { padding: 8 }] },
    ),
  );
}

function pause() {
  const d = new Doc("pause", 800, 360);
  const option = (label, action, opts={}) => button(label, action, {width:232,height:32,...opts});
  add(d,fullScreen([
    bold("PAUSED",24),vgap(12),option("RESUME","resume",{color:C.accent}),vgap(5),
    showTall(d.v("leader",1),232,37,column([option("RESTART","retry"),vgap(5)])),
    option("FIELD GUIDE","guide",{value:"units"}),vgap(5),
    option("STRATEGY","guide",{value:"current"}),vgap(5),
    option("SETTINGS","settings"),vgap(5),
    showTall(d.v("leader",1),232,36,column([option("","spectators",{height:31,describe:"Toggle spectator access",sub:row([
      showWide(d.v("sharing"),220,22,bold("STOP SHARING",12,C.amber)),
      showWide("(1 - "+d.v("sharing")+")",220,22,bold("ALLOW WI-FI SPECTATORS",12,C.cyan))])}),vgap(5)])),
    option("QUIT","quit",{color:C.danger}),
  ],"#AD030D1A"));
}

const RESULTS = {
  won: ["RIVAL CORE DOWN", C.cyan],
  lost: ["DEFEAT   /   CORE LOST", C.red],
  draw: ["BOTH CORES LOST", C.amber],
};

function results(id, [heading, color]) {
  const d = new Doc(`results_${id}`, 800, 360);
  const leader = d.v("leader", 1);
  const line = (label, a, b) =>
    row([text(label, 14, C.soft, { modifiers: [{ width: 156 }] }), { box: { modifiers: [{ width: 70 }], children: [num(d.v(a), 14, C.ally)] } }, num(d.v(b), 14, C.rival)]);
  add(d, column([
    bold(heading, 30, color),
    vgap(4),
    row([num(d.v("minutes"), 14), text(":", 14), num(d.v("tens"), 14), num(d.v("ones"), 14)]),
    vgap(10),
    column([
      row([
        text("MATCH TOTALS", 10, C.soft, { modifiers: [{ width: 156 }] }),
        text("ALLIES", 10, C.ally, { modifiers: [{ width: 70 }] }),
        text("RIVAL", 10, C.rival),
      ]),
      vgap(3),
      rule(296, 1, "#FF34536B"),
      vgap(3),
      vgap(4),line("Flux mined", "minedA", "minedB"),
      vgap(4),line("Units launched", "launchedA", "launchedB"),
      vgap(4),line("Units destroyed", "killsA", "killsB"),
      vgap(4),line("Structures built", "builtA", "builtB"),
      vgap(4),line("Ships lost", "shipsA", "shipsB"),
    ]),
    vgap(12),
    row([bold("TOTAL SCORE",15),gap(38),num(d.v("totalScore"),26,C.amber)]),
    vgap(8),
    showTall(`(1 - ${leader})`, 240, 22, text("The host picks what comes next.", 12, C.soft), "center"),
    showTall(d.v("finished"),420,46,row([
      showWide(leader, 130, 44, row([button("AGAIN", "retry", { width: 120 }), gap(10)])),
      ...(id === "won"
        ? [showWide(`${leader} * ${d.v("hasNext")}`, 160, 44, row([button("NEXT MISSION", "next", { width: 150, color: C.accent }), gap(10)]))]
        : []),
      button("QUIT", "quit", { width: 120 }),
    ])),
    showTall("(1 - " + d.v("finished") + ")",300,46,text("Tap or press R3 to skip",14,C.soft)),
  ],{modifiers:["fillMaxSize",{padding:26}],verticalAlignment:"center"}));
}

/** Settings the app keeps. `id` is the key the host stores and the value of the `toggle` action. */
function planBar(duo) {
  const d = new Doc(duo ? "plan_duo" : "plan_solo", 460, 44);
  add(d, row([
    gap(10), column([bold("DRAW ON MAP", 12, C.cyan), text(duo ? "Allies in gold / violet" : "Plan before start", 10, duo ? C.amber : C.soft)]),
    stretch(),
    showWide(d.v("canShare"), 128, 36, button("", "share_preference", {
      width: 122, height: 36, describe: "Toggle Wi-Fi viewers", sub: row([
        showWide(d.v("shareEnabled"), 118, 24, bold("WI-FI VIEWERS ON", 11, C.cyan)),
        showWide("(1 - "+d.v("shareEnabled")+")", 118, 24, bold("WI-FI VIEWERS OFF", 11, C.soft)),
      ]),
    })),
    button("UNDO", "undo_plan", {width: 67, height: 36, size: 11}), gap(6),
    button("CLEAR MINE", "clear_plan", {width: 90, height: 36, size: 11}), gap(6),
  ], { modifiers: ["fillMaxSize", {background: C.bar}] }));
}

const SETTINGS = [
  { id: "hideStick", label: "Hide joystick" },
  { id: "largeStick", label: "Larger joystick" },
  { id: "sensitive", label: "Sensitive steering" },
  { id: "sound", label: "Sound effects" },
  { id: "particles", label: "Particle effects" },
  { id: "fps", label: "Show frame rate" },
  { id: "net", label: "Co-op network stats" },
];

function controller() {
  const d = new Doc("controller", 800, 360);
  const actions = { SELECT: "Select at cursor", BACK: "Cancel / back", PAUSE: "Pause / resume", ARMY: "Army / deploy", INTERACT: "Interact / production" };
  const names = ["A   /   Cross", "B   /   Circle", "Menu   /   Options", "X   /   Square", "Y   /   Triangle"];
  const colors = ["#FF79E3A9", "#FFFF938F", C.soft, C.cyan, C.amber];
  const mappings = [0, 1, 3, 4, 2].flatMap(i => [
    button("", "map_button", {
      value: i, width: 356, height: 34, describe: names[i], mark: d.v("selected_" + i),
      sub: row([
        { box: { modifiers: [{ width: 154 }], horizontalAlignment: "start", children: [bold(names[i], 14, colors[i])] } },
        ...Object.entries(actions).map(([key, label]) => showWide(d.v("button_" + i + "_" + key), 166, 22, bold(label, 14))),
      ]),
    }), vgap(6),
  ]);
  function axis(label, action) {
    const on = d.v(action);
    return button(label, action, {
      width: 176, height: 62, size: 14,
      sub: row([showWide(on, 142, 20, bold("Inverted Y", 12, C.cyan)), showWide("(1 - " + on + ")", 142, 20, text("Normal Y", 12, C.soft))]),
    });
  }
  const active = d.v("calibrating");
  add(d, fullScreen([
    row([bold("CONTROLLER",20),gap(16),
      showWide(active,310,22,bold("Press X or Square on your controller",13,C.amber)),
      showWide(d.v("mapping"),310,22,bold("Choose another row to swap",13,C.amber)),
      showWide(d.v("normal"),310,22,text("Select two rows to swap actions",13,C.soft)),
      stretch(),button("Reset defaults","reset_controller",{width:140,height:38,size:13}),gap(10),
      button("BACK","back",{width:100,height:38,color:C.accent})]),
    vgap(12),
    row([column([
        row([bold("LT   Upgrade",12,C.cyan),gap(25),bold("LB / RB   Cycle",12),gap(25),bold("RT   Build",12,C.amber)]),
        vgap(134),
        row([text("STICK   X  ",11,C.soft),num(d.v("axisX"),12,C.cyan),gap(16),text("Y  ",11,C.soft),num(d.v("axisY"),12,C.cyan)]),
        vgap(8),row([axis("Left stick   /   Fly","invert_flight"),gap(10),axis("Right stick   /   Aim","invert_cursor")]),
        vgap(6), bold("Menus     R3 Select     L3 Back", 12, C.cyan),
        bold("Powers    L3 Open / cycle     R3 Activate", 12, C.amber),
      ]),gap(50),column([
        row([bold("BUTTON CHECK",12,C.cyan),gap(18),
          showWide(d.v("idle"),173,18,text("Press a face button",12,C.soft)),
          ...names.map((name,i)=>showWide(d.v("last_"+i),173,18,bold(name,13,colors[i])))]),
        vgap(6),
        button("", "calibrate", {width:362,height:43,color:C.accent,describe:"Match X to your controller",
          sub:row([showWide(active,335,22,bold("Waiting for X   /   Tap to cancel",13)),
            showWide("(1 - "+active+")",335,22,row([
              showWide(d.v("reversed"),194,20,bold("X and Y corrected",13)),
              showWide("(1 - "+d.v("reversed")+")",194,20,text("X and Y reversed?",13)),
              bold("Match X  >",14)]))])}),
        vgap(8), ...mappings,
      ])]),
  ], "#15071425"));
}

function settings() {
  const d = new Doc("settings", 800, 360);
  const pill = (on) => row([
    bold(on ? "ON" : "OFF", 10, on ? C.cyan : C.soft), gap(6),
    row([gap(on ? 16 : 3), {box:{modifiers:[{width:12},{height:12},{clip:{type:"roundRect",radius:6}},
      {background:on ? C.cyan : C.soft}]}}], {modifiers:[{width:31},{height:18},{clip:{type:"roundRect",radius:9}},
      {background:on ? "#FF12574F" : "#FF41566A"}]}),
  ]);
  const toggle = (id) => {
    const setting = SETTINGS.find(s => s.id === id);
    const on = d.v("set_" + id);
    return button("", "toggle", {value:id, describe:setting.label, width:254, height:43,color:"#EE152E46",
      sub:row([{box:{modifiers:[{width:164}],horizontalAlignment:"start",children:[bold(setting.label,13)]}},
        showWide(on,65,24,pill(true)),showWide("(1 - "+on+")",65,24,pill(false))])});
  };
  const pad = d.v("pad");
  const header = label => column([bold(label,11,C.cyan),vgap(7)]);
  const pane = children => column(children,{modifiers:[{clip:{type:"roundRect",radius:10}},{background:"#EC071626"},{padding:12}]});
  add(d,fullScreen([
    row([symbol("settings",21,C.cyan),gap(9),bold("SETTINGS",20),stretch(),button("BACK","back",{width:95,height:36,size:12})],
        {modifiers:[{width:568}]}),
    vgap(12),
    row([pane([
      header("FLIGHT CONTROLS"), toggle("hideStick"), vgap(5), toggle("largeStick"), vgap(5), toggle("sensitive"),
      vgap(7),text("Hiding the stick keeps touch steering on.",11,C.soft),vgap(11),
      button("", "controller", {width:254,height:46,color:"#FF125A9A",describe:"Controller settings",
        sub:row([bold("CONTROLLER",13),gap(14),showWide(pad,95,20,bold("Connected",12,C.cyan)),
          showWide("(1 - "+pad+")",95,20,text("Disconnected",12)),bold(">",15)])}),
    ]),gap(12),pane([
      header("SOUND & VISUALS"),toggle("sound"),vgap(5),toggle("particles"),vgap(12),
      header("DIAGNOSTICS"),toggle("fps"),vgap(5),toggle("net"),
    ])]),
  ],"#6A03101C"));
}

// The same RemoteCompose artwork used by the build palette and field guide.
for (const id of [...structures,...units].map(item=>item.id).concat(["ic_launch","flight","overdrive","shield","gravity","emp"])) {
  const d = new Doc("pilot_" + id, 36, 36);
  add(d, {box:{modifiers:["fillMaxSize"],horizontalAlignment:"center",verticalAlignment:"center",
    children:[parts[id] ? picture(id,34) : symbol(id,28, id === "emp" ? C.amber : C.cyan)]}});
}

// ---- Write, validate, compile --------------------------------------------------------------------------

hud();
for (const m of missions) palette(m);
for (const s of structures) structureCard(s);
for (const m of missions) army(m);
for (const [id, label] of Object.entries(ACTIONS)) thumbButton(id, label, `ic_${id}`, id === "build" ? C.accent : "#FF2A6B5C");
{
  const d = new Doc("powers", LAYOUT.actionWidth, LAYOUT.actionHeight);
  add(d, button("L3   POWERS", "powers", {
    width: LAYOUT.actionWidth, height: LAYOUT.actionHeight, size: 10, color: "#FF453D86",
    sub: column([
      showTall(d.v("powerReady"), 84, 18, bold("READY", 11, C.cyan), "center"),
      showTall(d.v("charging"), 84, 18, row([num(d.v("chargeSeconds"), 14, C.amber), text(" s", 11)]), "center"),
    ]),
  }));
  const menu = new Doc("power_menu", 424, LAYOUT.actionHeight);
  const choices = [
    ["OVERDRIVE", "+30% speed", "8s", "#FF146456"],
    ["SHIELD", "30% less harm", "7s", "#FF215691"],
    ["GRAVITY", "Slow foes 30%", "6s", "#FF58428F"],
    ["EMP", "Jam up to 3 guns", "3s", "#FF87462B"],
  ];
  add(menu, row([
    ...choices.flatMap(([id, effect, time, color]) => [
      button(id, "power", { value: id, width: 94, height: 60, size: 11, color,
        mark: menu.v("focus_" + id),
        sub: column([text(effect, 10), bold(time, 11, C.cyan)], { horizontalAlignment: "center" }) }),
      gap(2),
    ]),
    button("Close", "powers", {width: 40, height: 60, size: 10}),
  ]));
}
thumbButton("army", "ARMY", "ic_launch", C.accent, (d) => num(d.v("reserve"), 14, C.cyan));
for (const mode of ["normal","factory","deploy"]) orders(mode);
{
  const d = new Doc("pad_powers", LAYOUT.hintWidth, LAYOUT.hintHeight);
  add(d, {box:{modifiers:["fillMaxSize",{background:C.bar}],horizontalAlignment:"center",verticalAlignment:"center",
    children:[row([bold("L3 or right stick",12,C.cyan),text("   Choose     ",12),bold("R3",12,C.amber),text("   Activate",12)])]}});
}
for (const [id, message] of Object.entries(HINTS)) hint(id, message);
title();
planBar(true);
planBar(false);
strategyGuides();
for (const mode of ["units", "structures", "controls"]) fieldGuide(mode);
sets.forEach((_, i) => missionSelect(i));
for (const m of missions) briefing(m);
lobbyCoop();
connecting();
for (const [id, words] of Object.entries(NOTICES)) notice(id, words);
netStats();
pause();
for (const [id, look] of Object.entries(RESULTS)) results(id, look);
settings();
controller();

const rcDir = join(assetsDir, "rc");
rmSync(jsonDir, { recursive: true, force: true });
rmSync(rcDir, { recursive: true, force: true });
mkdirSync(jsonDir, { recursive: true });
mkdirSync(rcDir, { recursive: true });

function compile(doc) {
  const source = join(jsonDir, `${doc.name}.json`);
  writeFileSync(source, `${JSON.stringify(doc.json, null, 2)}\n`);
  return new Promise((resolve) => {
    execFile(process.execPath, [rcTool, "compile", source, join(rcDir, `${doc.name}.rc`)], (error, stdout, stderr) => {
      let report = null;
      try {
        report = JSON.parse(stdout);
      } catch {
        // Not a report; fall through to the raw output.
      }
      if (report?.valid === true && !error) return resolve(null);
      const errors = report?.errors?.map((e) => `${e.code ?? ""} ${e.path ?? ""} ${e.message}`.trim());
      resolve(`${doc.name}: ${errors?.join("; ") || stderr.trim() || stdout.trim() || error?.message}`);
    });
  });
}

const failures = [];
const queue = [...docs];
await Promise.all(
  Array.from({ length: 8 }, async () => {
    for (let doc = queue.shift(); doc; doc = queue.shift()) {
      const failure = await compile(doc);
      if (failure) failures.push(failure);
    }
  }),
);
if (failures.length) {
  console.error(`RemoteCompose documents failed validation:\n  ${failures.sort().join("\n  ")}`);
  process.exit(1);
}

writeFileSync(
  join(rcDir, "index.json"),
  `${JSON.stringify({ layout: LAYOUT, documents: docs.map((d) => d.name).sort(), settings: SETTINGS.map((s) => s.id) }, null, 2)}\n`,
);
console.log(`${docs.length} RemoteCompose documents compiled to ${rcDir}`);
