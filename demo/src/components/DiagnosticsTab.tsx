import React, { useCallback, useEffect, useRef, useState } from "react";
import type { BLEDeviceManager } from "@tomquist/hmjs-ble";
import { DeviceFamily, familySupports } from "@tomquist/hmjs-protocol";
import { shareJsonFile } from "../utils/shareJson.js";

interface DiagnosticsTabProps {
  isConnected: boolean;
  family?: DeviceFamily;
  manager: BLEDeviceManager | null;
  deviceId?: string;
  deviceName?: string;
  log: (message: string) => void;
}

export interface DiagnosticSample {
  timestamp: string;
  inputPowerWatts: number | null;
  input1PowerWatts: number | null;
  input2PowerWatts: number | null;
  storedEnergyWh: number | null;
  socPercent: number | null;
  cellVoltagesMv: number[] | null;
}

export interface DiagnosticSession {
  schemaVersion: 1;
  device: {
    id: string;
    name: string;
    family: DeviceFamily;
  };
  pollIntervalSeconds: 60;
  startedAt: string;
  active: boolean;
  samples: DiagnosticSample[];
}

const STORAGE_PREFIX = "hmjs.diagnostics.";
const POLL_INTERVAL_MS = 60_000;

const sessionStorageKey = (deviceId: string) => `${STORAGE_PREFIX}${deviceId}`;

const blankSession = (
  deviceId: string,
  deviceName: string,
  family: DeviceFamily,
): DiagnosticSession => ({
  schemaVersion: 1,
  device: { id: deviceId, name: deviceName, family },
  pollIntervalSeconds: 60,
  startedAt: new Date().toISOString(),
  active: false,
  samples: [],
});

const loadSession = (
  deviceId: string,
  deviceName: string,
  family: DeviceFamily,
): DiagnosticSession => {
  try {
    const value = localStorage.getItem(sessionStorageKey(deviceId));
    if (value) {
      const parsed = JSON.parse(value) as DiagnosticSession;
      if (
        parsed.schemaVersion === 1 &&
        Array.isArray(parsed.samples) &&
        parsed.pollIntervalSeconds === 60
      ) {
        return {
          ...parsed,
          device: { id: deviceId, name: deviceName, family },
        };
      }
    }
  } catch {
    // A damaged local record must not prevent a new diagnostic session.
  }
  return blankSession(deviceId, deviceName, family);
};

export const listDiagnosticSessions = (): DiagnosticSession[] => {
  const sessions: DiagnosticSession[] = [];
  for (let index = 0; index < localStorage.length; index += 1) {
    const key = localStorage.key(index);
    if (!key?.startsWith(STORAGE_PREFIX)) continue;
    try {
      const parsed = JSON.parse(
        localStorage.getItem(key) ?? "",
      ) as DiagnosticSession;
      if (
        parsed.schemaVersion === 1 &&
        parsed.device?.id &&
        parsed.samples?.length &&
        parsed.pollIntervalSeconds === 60
      ) {
        sessions.push(parsed);
      }
    } catch {
      // Ignore unrelated or damaged local records.
    }
  }
  return sessions.sort((a, b) =>
    (b.samples.at(-1)?.timestamp ?? "").localeCompare(
      a.samples.at(-1)?.timestamp ?? "",
    ),
  );
};

const asRecord = (value: unknown): Record<string, unknown> =>
  value !== null && typeof value === "object"
    ? (value as Record<string, unknown>)
    : {};

const numberOrNull = (value: unknown): number | null =>
  typeof value === "number" && Number.isFinite(value) ? value : null;

const cellsOrNull = (value: unknown): number[] | null =>
  Array.isArray(value) && value.every((cell) => typeof cell === "number")
    ? (value as number[])
    : null;

export const collectDiagnosticSample = async (
  manager: BLEDeviceManager,
  family: DeviceFamily,
): Promise<DiagnosticSample> => {
  let input1: number | null = null;
  let input2: number | null = null;
  let storedEnergy: number | null = null;
  let soc: number | null = null;
  let cells: number[] | null = null;

  if (family === "b2500") {
    const runtime = await manager.getRuntimeInfo();
    const cellInfo = await manager.getCellInfo();
    input1 = numberOrNull(runtime?.in1Power);
    input2 = numberOrNull(runtime?.in2Power);
    storedEnergy = numberOrNull(runtime?.remainingCapacity);
    soc = numberOrNull(cellInfo?.soc) ?? numberOrNull(runtime?.soc);
    if (soc !== null && runtime?.soc === soc) soc /= 10;
    cells = cellsOrNull(cellInfo?.cellVoltages);
  } else {
    if (family === "meter") {
      throw new Error("Diagnostic battery logging is not available for meters");
    }

    const status = asRecord(await manager.getStatus());
    input1 = numberOrNull(status.acPower);
    storedEnergy = numberOrNull(status.remainingEnergy);
    soc = numberOrNull(status.soc);

    if (familySupports(family, "BATTERY_INFO")) {
      const battery = asRecord(await manager.getBatteryInfo());
      storedEnergy = numberOrNull(battery.remainingEnergy) ?? storedEnergy;
      soc = numberOrNull(battery.soc) ?? soc;
      cells = cellsOrNull(battery.cellVoltages);
    }
  }

  const knownInputs = [input1, input2].filter(
    (value): value is number => value !== null,
  );
  return {
    timestamp: new Date().toISOString(),
    inputPowerWatts:
      knownInputs.length > 0
        ? knownInputs.reduce((sum, value) => sum + value, 0)
        : null,
    input1PowerWatts: input1,
    input2PowerWatts: input2,
    storedEnergyWh: storedEnergy,
    socPercent: soc,
    cellVoltagesMv: cells,
  };
};

const DiagnosticsTab: React.FC<DiagnosticsTabProps> = ({
  isConnected,
  family,
  manager,
  deviceId,
  deviceName,
  log,
}) => {
  const [availableSessions, setAvailableSessions] = useState(() =>
    listDiagnosticSessions(),
  );
  const [selectedDeviceId, setSelectedDeviceId] = useState(
    () => deviceId ?? listDiagnosticSessions()[0]?.device.id ?? "",
  );
  const activeFamily = family ?? "b2500";
  const selectedSessionId = selectedDeviceId || deviceId || "";
  const selectedSessionName =
    availableSessions.find(
      (savedSession) => savedSession.device.id === selectedSessionId,
    )?.device.name ??
    (selectedSessionId === deviceId ? deviceName : undefined) ??
    "Unnamed battery";
  const selectedSessionFamily =
    availableSessions.find(
      (savedSession) => savedSession.device.id === selectedSessionId,
    )?.device.family ?? activeFamily;
  const [session, setSession] = useState(() =>
    selectedSessionId
      ? loadSession(
          selectedSessionId,
          selectedSessionName,
          selectedSessionFamily,
        )
      : null,
  );
  const [polling, setPolling] = useState(false);
  const [lastError, setLastError] = useState("");
  const pollingRef = useRef(false);
  const logRef = useRef(log);
  logRef.current = log;

  const saveSession = useCallback((next: DiagnosticSession) => {
    localStorage.setItem(
      sessionStorageKey(next.device.id),
      JSON.stringify(next),
    );
    setSession(next);
    setAvailableSessions(listDiagnosticSessions());
  }, []);

  const poll = useCallback(async () => {
    if (
      !manager ||
      !isConnected ||
      !deviceId ||
      selectedSessionId !== deviceId ||
      !family ||
      !session ||
      pollingRef.current
    ) {
      return;
    }
    pollingRef.current = true;
    setPolling(true);
    setLastError("");
    try {
      const sample = await collectDiagnosticSample(manager, family);
      setSession((current) => {
        if (!current) return current;
        const next = {
          ...current,
          device: {
            id: deviceId,
            name: deviceName ?? "Unnamed battery",
            family,
          },
          samples: [...current.samples, sample],
        };
        localStorage.setItem(sessionStorageKey(deviceId), JSON.stringify(next));
        return next;
      });
      logRef.current(`Diagnostic sample recorded at ${sample.timestamp}`);
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      setLastError(message);
      logRef.current(`Diagnostic polling failed: ${message}`);
    } finally {
      pollingRef.current = false;
      setPolling(false);
    }
  }, [
    deviceId,
    deviceName,
    family,
    isConnected,
    manager,
    selectedSessionId,
    session,
  ]);

  useEffect(() => {
    const sessions = listDiagnosticSessions();
    setAvailableSessions(sessions);
    const nextId = deviceId ?? selectedDeviceId ?? sessions[0]?.device.id ?? "";
    if (nextId !== selectedDeviceId) setSelectedDeviceId(nextId);
    setSession(
      nextId
        ? loadSession(
            nextId,
            nextId === deviceId
              ? (deviceName ?? "Unnamed battery")
              : (sessions.find((saved) => saved.device.id === nextId)?.device
                  .name ?? "Unnamed battery"),
            nextId === deviceId
              ? activeFamily
              : (sessions.find((saved) => saved.device.id === nextId)?.device
                  .family ?? activeFamily),
          )
        : null,
    );
  }, [activeFamily, deviceId, deviceName, selectedDeviceId]);

  useEffect(() => {
    if (!session?.active || !isConnected || selectedSessionId !== deviceId)
      return;
    void poll();
    const timer = window.setInterval(() => void poll(), POLL_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [deviceId, isConnected, poll, selectedSessionId, session?.active]);

  useEffect(() => {
    window.HMAndroidDiagnostics?.setKeepScreenOn(
      Boolean(session?.active && isConnected && selectedSessionId === deviceId),
    );
    return () => window.HMAndroidDiagnostics?.setKeepScreenOn(false);
  }, [deviceId, isConnected, selectedSessionId, session?.active]);

  const start = () => {
    if (!session) return;
    const next =
      session.samples.length === 0
        ? { ...session, startedAt: new Date().toISOString(), active: true }
        : { ...session, active: true };
    saveSession(next);
  };

  const stop = () => session && saveSession({ ...session, active: false });

  const clear = () => {
    if (!session) return;
    if (
      !window.confirm(
        "Delete all locally stored diagnostic samples for this device?",
      )
    ) {
      return;
    }
    localStorage.removeItem(sessionStorageKey(session.device.id));
    const remaining = listDiagnosticSessions();
    setAvailableSessions(remaining);
    const nextId = deviceId ?? remaining[0]?.device.id ?? "";
    setSelectedDeviceId(nextId);
    setSession(
      deviceId
        ? blankSession(deviceId, deviceName ?? "Unnamed battery", activeFamily)
        : nextId
          ? loadSession(
              nextId,
              remaining[0].device.name,
              remaining[0].device.family,
            )
          : null,
    );
  };

  const exportJson = async () => {
    if (!session?.samples.length) return;
    const exportData = {
      ...session,
      active: false,
      exportedAt: new Date().toISOString(),
    };
    const fileName = `b2500-evidence-${(session.device.name || "device")
      .replace(/[^a-z0-9_-]+/gi, "-")
      .replace(/^-|-$/g, "")
      .toLowerCase()}-${new Date().toISOString().replace(/[:.]/g, "-")}.json`;
    await shareJsonFile(fileName, JSON.stringify(exportData, null, 2));
  };

  const latest = session?.samples.at(-1);
  const unavailable = session?.device.family === "meter";
  const liveConnection = Boolean(
    isConnected && deviceId && selectedSessionId === deviceId,
  );

  if (!session) {
    return (
      <div className="diagnostics-panel">
        <h2>Battery diagnostics</h2>
        <p>
          No recordings are stored on this phone yet. Connect to a battery to
          start the first recording.
        </p>
      </div>
    );
  }

  return (
    <div className="diagnostics-panel">
      <div className="diagnostics-heading">
        <div>
          <h2>Battery diagnostics</h2>
          <p>
            Saved samples remain available when the battery is disconnected.
            Connect the selected battery to record more.
          </p>
          {availableSessions.length > 1 && (
            <label className="diagnostic-session-selector">
              Saved battery:
              <select
                value={selectedSessionId}
                onChange={(event) => setSelectedDeviceId(event.target.value)}
              >
                {availableSessions.map((saved) => (
                  <option key={saved.device.id} value={saved.device.id}>
                    {saved.device.name} ({saved.device.id}) —{" "}
                    {saved.samples.length} samples
                  </option>
                ))}
              </select>
            </label>
          )}
        </div>
        <span className={`recording-badge ${session.active ? "active" : ""}`}>
          {session.active ? (isConnected ? "Recording" : "Waiting") : "Stopped"}
        </span>
      </div>

      <div className="button-group diagnostics-actions">
        <button
          onClick={start}
          disabled={session.active || !liveConnection || unavailable}
        >
          Start recording
        </button>
        <button onClick={stop} disabled={!session.active}>
          Stop
        </button>
        <button
          onClick={() => void poll()}
          disabled={!liveConnection || polling || unavailable}
        >
          Sample now
        </button>
        <button
          onClick={() => void exportJson()}
          disabled={session.samples.length === 0}
        >
          Export / share JSON
        </button>
        <button
          className="danger-button"
          onClick={clear}
          disabled={session.samples.length === 0}
        >
          Clear
        </button>
      </div>

      <div className="diagnostic-summary">
        <div>
          <strong>Samples</strong>
          <span>{session.samples.length}</span>
        </div>
        <div>
          <strong>Started</strong>
          <span>
            {session.samples.length
              ? new Date(session.startedAt).toLocaleString()
              : "-"}
          </span>
        </div>
        <div>
          <strong>Last sample</strong>
          <span>
            {latest ? new Date(latest.timestamp).toLocaleString() : "-"}
          </span>
        </div>
      </div>

      {polling && <p className="diagnostic-status">Reading battery data...</p>}
      {!liveConnection && (
        <p className="diagnostic-status">
          Offline view — connect to {session.device.name} to record new samples.
        </p>
      )}
      {lastError && <p className="error-message">{lastError}</p>}
      {unavailable && (
        <p className="error-message">
          Battery diagnostics are only available for battery devices.
        </p>
      )}

      {latest && (
        <div className="table-container">
          <table>
            <tbody>
              <tr>
                <td>Input power</td>
                <td>{latest.inputPowerWatts ?? "-"} W</td>
              </tr>
              {latest.input2PowerWatts !== null && (
                <tr>
                  <td>Input 1 / Input 2</td>
                  <td>
                    {latest.input1PowerWatts ?? "-"} W /{" "}
                    {latest.input2PowerWatts} W
                  </td>
                </tr>
              )}
              <tr>
                <td>Stored energy</td>
                <td>{latest.storedEnergyWh ?? "-"} Wh</td>
              </tr>
              <tr>
                <td>State of charge</td>
                <td>{latest.socPercent ?? "-"}%</td>
              </tr>
              <tr>
                <td>Cell voltages</td>
                <td>
                  {latest.cellVoltagesMv
                    ? latest.cellVoltagesMv
                        .map((voltage, index) => `C${index + 1}: ${voltage}`)
                        .join(" mV, ") + " mV"
                    : "-"}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
};

export default DiagnosticsTab;

declare global {
  interface Window {
    HMAndroidDiagnostics?: {
      setKeepScreenOn(enabled: boolean): void;
      shareDebugLog(): void;
      log(message: string): void;
    };
  }
}
