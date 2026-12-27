const fs = require("node:fs"),
  vm = require("node:vm"),
  assert = require("node:assert/strict");
let tick,
  clock = 20000,
  timestamp = 0,
  loss = 0,
  received = 0,
  rtt = 0.1,
  last;
const context = {
  window: { addEventListener() {} },
  Date: { now: () => clock },
  setInterval: (fn) => ((tick = fn), 1),
  clearInterval: () => {},
  setTimeout,
  clearTimeout,
  console,
};
vm.createContext(context);
vm.runInContext(
  fs.readFileSync(
    require("node:path").join(__dirname, "../../web/meeting_io.js"),
    "utf8",
  ),
  context,
);
const sender = {
  track: { kind: "video" },
  getParameters: () => ({ encodings: [{}] }),
  setParameters: async (p) => {
    last = p.encodings[0];
  },
};
const pc = {
  getSenders: () => [sender],
  getStats: async () => [
    {
      type: "outbound-rtp",
      kind: "video",
      timestamp: (timestamp += 2000),
      bytesSent: timestamp * 20,
      framesPerSecond: 24,
    },
    {
      type: "remote-inbound-rtp",
      kind: "video",
      packetsLost: loss,
      packetsReceived: received,
    },
    {
      type: "candidate-pair",
      state: "succeeded",
      nominated: true,
      currentRoundTripTime: rtt,
    },
  ],
};
(async () => {
  const stop = context.window.mmrAutoVideo(pc, () => {});
  await Promise.resolve();
  assert.equal(last.maxBitrate, 2500000);
  for (let i = 0; i < 9; i++) {
    clock += 2000;
    loss += 12;
    received += 88;
    rtt = 0.5;
    await tick();
  }
  assert.equal(last.maxBitrate, 200000);
  for (let i = 0; i < 10; i++) {
    clock += 2000;
    received += 100;
    rtt = 0.1;
    await tick();
  }
  assert.equal(last.maxBitrate, 600000);
  for (let i = 0; i < 10; i++) {
    clock += 2000;
    received += 100;
    await tick();
  }
  assert.equal(last.maxBitrate, 2500000);
  stop();
  const encodings = ["low", "mid", "high"].map((rid) => ({ rid }));
  const layered = {
    ...pc,
    getSenders: () => [
      {
        track: { kind: "video" },
        getParameters: () => ({ encodings }),
        setParameters: async () => {},
      },
    ],
  };
  await context.window.mmrSetDemand(layered, ["high"]);
  const stopLayers = context.window.mmrAutoVideo(layered, () => {}, true);
  await Promise.resolve();
  assert.deepEqual(
    encodings.map((e) => e.active),
    [false, false, true],
  );
  assert.equal(encodings[2].maxFramerate, 24);
  for (let i = 0; i < 9; i++) {
    clock += 2000;
    loss += 12;
    received += 88;
    rtt = 0.5;
    await tick();
  }
  assert.equal(
    encodings[2].active,
    true,
    "Network adaptation must not strand a receiver on a paused RID",
  );
  assert.equal(encodings[2].maxBitrate, 200000);
  await context.window.mmrSetDemand(layered, ["low"]);
  await context.window.mmrSetDemand(layered, ["high"]);
  assert.equal(
    encodings[2].maxBitrate,
    2500000,
    "New main must start at the highest quality",
  );
  assert.equal(encodings[2].scaleResolutionDownBy, 1);
  await context.window.mmrSetDemand(layered, ["low"]);
  assert.deepEqual(
    encodings.map((e) => e.active),
    [true, false, false],
  );
  await context.window.mmrSetDemand(layered, []);
  assert.deepEqual(
    encodings.map((e) => e.active),
    [false, false, false],
  );
  stopLayers();
  let pending = false,
    overlaps = 0;
  let saved = ["low", "mid", "high"].map((rid) => ({ rid }));
  const ordered = {
    getSenders: () => [
      {
        track: { kind: "video" },
        getParameters: () => ({ encodings: saved.map((e) => ({ ...e })) }),
        setParameters: async (p) => {
          if (pending) overlaps++;
          pending = true;
          await new Promise((resolve) => setTimeout(resolve, 1));
          saved = p.encodings;
          pending = false;
        },
      },
    ],
    getStats: pc.getStats,
  };
  const stopOrdered = context.window.mmrAutoVideo(ordered, () => {});
  await Promise.all([
    context.window.mmrSetDemand(ordered, ["low"]),
    context.window.mmrSetDemand(ordered, ["high"]),
  ]);
  assert.equal(overlaps, 0);
  assert.deepEqual(
    saved.map((e) => e.active),
    [false, false, true],
  );
  stopOrdered();
  // ICE can be connected and RTT healthy even when the requested screen RID
  // has not delivered a single decodable frame.
  const choices = [];
  let framesDecoded = 0;
  const receiver = {
    connectionState: "connected",
    getStats: async () => [
      { type: "candidate-pair", nominated: true, state: "succeeded", currentRoundTripTime: .08 },
      { type: "inbound-rtp", kind: "video", id: "screen", framesDecoded,
        packetsLost: 0, packetsReceived: 0 },
    ],
  };
  const stopScreen = context.window.mmrReceiveQuality(
    receiver, "high", async (layer) => choices.push(layer), true,
  );
  const advance = async (count) => {
    for (let i = 0; i < count; i++) {
      clock += 2000;
      await tick();
    }
  };
  await advance(3);
  assert.deepEqual(choices, ["low"], "Recover a screen missing its first frame");
  await advance(2);
  assert.deepEqual(choices, ["low"], "Avoid a retry storm");
  framesDecoded = 1;
  await advance(6);
  assert.deepEqual(choices, ["low", "high"], "Restore HD after a healthy start");
  await advance(6);
  assert.deepEqual(choices, ["low", "high"], "A static slide is not a missing first frame");
  stopScreen();
  console.log(
    "PASS adaptive video reduces bitrate under loss and recovers with hysteresis",
  );
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
