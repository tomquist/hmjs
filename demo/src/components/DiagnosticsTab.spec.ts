import type { BLEDeviceManager } from "@tomquist/hmjs-ble";
import {
  collectDiagnosticSample,
  listDiagnosticSessions,
} from "./DiagnosticsTab";

describe("collectDiagnosticSample", () => {
  beforeEach(() => localStorage.clear());

  it("combines B2500 input power and records cells, energy and SOC", async () => {
    const manager = {
      getRuntimeInfo: jest.fn().mockResolvedValue({
        in1Power: 400,
        in2Power: 125,
        remainingCapacity: 1775,
        soc: 711,
      }),
      getCellInfo: jest.fn().mockResolvedValue({
        soc: 71.1,
        cellVoltages: [3310, 3314, 3308],
      }),
    } as unknown as BLEDeviceManager;

    const sample = await collectDiagnosticSample(manager, "b2500");

    expect(sample).toEqual(
      expect.objectContaining({
        inputPowerWatts: 525,
        input1PowerWatts: 400,
        input2PowerWatts: 125,
        storedEnergyWh: 1775,
        socPercent: 71.1,
        cellVoltagesMv: [3310, 3314, 3308],
      }),
    );
    expect(new Date(sample.timestamp).toISOString()).toBe(sample.timestamp);
  });

  it("uses the battery reply for newer device cell data", async () => {
    const manager = {
      getStatus: jest.fn().mockResolvedValue({
        acPower: -220,
        remainingEnergy: 2400,
        soc: 88,
      }),
      getBatteryInfo: jest.fn().mockResolvedValue({
        remainingEnergy: 2390,
        soc: 87.5,
        cellVoltages: [3400, 3402],
      }),
    } as unknown as BLEDeviceManager;

    await expect(collectDiagnosticSample(manager, "venus3")).resolves.toEqual(
      expect.objectContaining({
        inputPowerWatts: -220,
        input1PowerWatts: -220,
        input2PowerWatts: null,
        storedEnergyWh: 2390,
        socPercent: 87.5,
        cellVoltagesMv: [3400, 3402],
      }),
    );
  });

  it("discovers saved recordings without a device connection", () => {
    localStorage.setItem(
      "hmjs.diagnostics.AA:BB:CC:DD:EE:FF",
      JSON.stringify({
        schemaVersion: 1,
        device: {
          id: "AA:BB:CC:DD:EE:FF",
          name: "Faulty B2500",
          family: "b2500",
        },
        pollIntervalSeconds: 60,
        startedAt: "2026-01-01T10:00:00.000Z",
        active: false,
        samples: [
          {
            timestamp: "2026-01-01T10:01:00.000Z",
            inputPowerWatts: 500,
            input1PowerWatts: 500,
            input2PowerWatts: null,
            storedEnergyWh: 1500,
            socPercent: 75,
            cellVoltagesMv: [3300, 3301],
          },
        ],
      }),
    );

    expect(listDiagnosticSessions()).toEqual([
      expect.objectContaining({
        device: expect.objectContaining({
          id: "AA:BB:CC:DD:EE:FF",
          name: "Faulty B2500",
        }),
      }),
    ]);
  });
});
