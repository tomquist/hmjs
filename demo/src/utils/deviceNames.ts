const STORAGE_KEY = "hmjs.deviceNames";

type DeviceNames = Record<string, string>;

const readNames = (): DeviceNames => {
  try {
    const value = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? "{}");
    return value && typeof value === "object" ? (value as DeviceNames) : {};
  } catch {
    return {};
  }
};

export const getRememberedDeviceNames = (): DeviceNames => readNames();

export const getRememberedDeviceName = (
  deviceId: string,
  fallback: string,
): string => readNames()[deviceId] || fallback;

export const rememberDeviceName = (deviceId: string, name: string): void => {
  const trimmed = name.trim();
  const names = readNames();
  if (trimmed) {
    names[deviceId] = trimmed;
  } else {
    delete names[deviceId];
  }
  localStorage.setItem(STORAGE_KEY, JSON.stringify(names));
};
