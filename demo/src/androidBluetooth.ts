import { getRememberedDeviceNames } from "./utils/deviceNames.js";

type NativeMethod =
  | "requestDevice"
  | "connect"
  | "getPrimaryService"
  | "getCharacteristic"
  | "startNotifications"
  | "stopNotifications"
  | "writeValue"
  | "disconnect";

interface AndroidBluetoothBridge {
  call(method: NativeMethod, requestId: string, payload: string): void;
}

type AndroidRequestDeviceOptions = {
  filters?: Array<{ namePrefix?: string }>;
  acceptAllDevices?: boolean;
  optionalServices?: Array<string | number>;
};

declare global {
  interface Window {
    HMAndroidBluetooth?: AndroidBluetoothBridge;
    __hmAndroidResolve?: (requestId: string, value: string) => void;
    __hmAndroidReject?: (requestId: string, message: string) => void;
    __hmAndroidNotification?: (
      deviceId: string,
      characteristicUuid: string,
      base64: string,
    ) => void;
    __hmAndroidDisconnect?: (deviceId: string) => void;
  }
}

type Listener = (event: Event) => void;

class Emitter {
  private readonly listeners = new Map<string, Set<Listener>>();

  addEventListener(type: string, listener: Listener): void {
    const listeners = this.listeners.get(type) ?? new Set<Listener>();
    listeners.add(listener);
    this.listeners.set(type, listeners);
  }

  removeEventListener(type: string, listener: Listener): void {
    this.listeners.get(type)?.delete(listener);
  }

  protected dispatch(type: string): void {
    for (const listener of this.listeners.get(type) ?? []) {
      listener.call(this, new Event(type));
    }
  }
}

function fullUuid(uuid: string | number): string {
  const text =
    typeof uuid === "number" ? uuid.toString(16) : uuid.toLowerCase();
  const short = text.replace(/^0x/, "");
  return /^[0-9a-f]{4}$/.test(short)
    ? `0000${short}-0000-1000-8000-00805f9b34fb`
    : short;
}

function bytesToBase64(value: BufferSource): string {
  const bytes =
    value instanceof ArrayBuffer
      ? new Uint8Array(value)
      : new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary);
}

function base64ToDataView(value: string): DataView {
  const binary = atob(value);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < binary.length; index += 1) {
    bytes[index] = binary.charCodeAt(index);
  }
  return new DataView(bytes.buffer);
}

class AndroidCharacteristic extends Emitter {
  value: DataView | null = null;

  constructor(
    readonly uuid: string,
    readonly service: AndroidService,
    private readonly bridge: AndroidBluetooth,
  ) {
    super();
  }

  async startNotifications(): Promise<this> {
    await this.bridge.call("startNotifications", {
      deviceId: this.service.device.id,
      characteristicUuid: this.uuid,
    });
    return this;
  }

  async stopNotifications(): Promise<this> {
    await this.bridge.call("stopNotifications", {
      deviceId: this.service.device.id,
      characteristicUuid: this.uuid,
    });
    return this;
  }

  async writeValueWithoutResponse(value: BufferSource): Promise<void> {
    await this.bridge.call("writeValue", {
      deviceId: this.service.device.id,
      characteristicUuid: this.uuid,
      base64: bytesToBase64(value),
    });
  }

  async writeValue(value: BufferSource): Promise<void> {
    await this.writeValueWithoutResponse(value);
  }

  notify(base64: string): void {
    this.value = base64ToDataView(base64);
    this.dispatch("characteristicvaluechanged");
  }
}

class AndroidService {
  constructor(
    readonly uuid: string,
    readonly device: AndroidDevice,
    private readonly bridge: AndroidBluetooth,
  ) {}

  async getCharacteristic(
    uuid: string | number,
  ): Promise<AndroidCharacteristic> {
    const characteristicUuid = fullUuid(uuid);
    await this.bridge.call("getCharacteristic", {
      deviceId: this.device.id,
      serviceUuid: this.uuid,
      characteristicUuid,
    });
    return this.bridge.characteristic(this.device.id, characteristicUuid, this);
  }
}

class AndroidServer {
  connected = false;

  constructor(
    readonly device: AndroidDevice,
    private readonly bridge: AndroidBluetooth,
  ) {}

  async connect(): Promise<this> {
    await this.bridge.call("connect", { deviceId: this.device.id });
    this.connected = true;
    return this;
  }

  disconnect(): void {
    this.connected = false;
    this.bridge
      .call("disconnect", { deviceId: this.device.id })
      .catch(() => {});
  }

  async getPrimaryService(uuid: string | number): Promise<AndroidService> {
    const serviceUuid = fullUuid(uuid);
    await this.bridge.call("getPrimaryService", {
      deviceId: this.device.id,
      serviceUuid,
    });
    return new AndroidService(serviceUuid, this.device, this.bridge);
  }
}

class AndroidDevice extends Emitter {
  readonly gatt: AndroidServer;

  constructor(
    readonly id: string,
    readonly name: string,
    bridge: AndroidBluetooth,
  ) {
    super();
    this.gatt = new AndroidServer(this, bridge);
  }

  disconnected(): void {
    this.gatt.connected = false;
    this.dispatch("gattserverdisconnected");
  }
}

interface PendingRequest {
  resolve(value: unknown): void;
  reject(error: Error): void;
}

export class AndroidBluetooth {
  private requestCounter = 0;
  private readonly pending = new Map<string, PendingRequest>();
  private readonly devices = new Map<string, AndroidDevice>();
  private readonly characteristics = new Map<string, AndroidCharacteristic>();

  constructor(private readonly native: AndroidBluetoothBridge) {
    window.__hmAndroidResolve = (requestId, value) => {
      const request = this.pending.get(requestId);
      if (!request) return;
      this.pending.delete(requestId);
      try {
        request.resolve(value === "" ? undefined : JSON.parse(value));
      } catch (error) {
        request.reject(
          error instanceof Error ? error : new Error(String(error)),
        );
      }
    };
    window.__hmAndroidReject = (requestId, message) => {
      const request = this.pending.get(requestId);
      if (!request) return;
      this.pending.delete(requestId);
      request.reject(new Error(message));
    };
    window.__hmAndroidNotification = (deviceId, uuid, value) => {
      this.characteristics.get(`${deviceId}:${fullUuid(uuid)}`)?.notify(value);
    };
    window.__hmAndroidDisconnect = (deviceId) => {
      this.devices.get(deviceId)?.disconnected();
    };
  }

  async requestDevice(
    options: AndroidRequestDeviceOptions,
  ): Promise<BluetoothDevice> {
    const selected = (await this.call("requestDevice", {
      ...options,
      filters: options.filters ?? [],
      rememberedNames: getRememberedDeviceNames(),
    })) as { id: string; name?: string | null };
    const existing = this.devices.get(selected.id);
    if (existing) return existing as unknown as BluetoothDevice;

    const device = new AndroidDevice(
      selected.id,
      selected.name ?? "Unknown device",
      this,
    );
    this.devices.set(device.id, device);
    return device as unknown as BluetoothDevice;
  }

  characteristic(
    deviceId: string,
    uuid: string,
    service: AndroidService,
  ): AndroidCharacteristic {
    const key = `${deviceId}:${uuid}`;
    const existing = this.characteristics.get(key);
    if (existing) return existing;
    const characteristic = new AndroidCharacteristic(uuid, service, this);
    this.characteristics.set(key, characteristic);
    return characteristic;
  }

  call(method: NativeMethod, payload: object): Promise<unknown> {
    const requestId = `${Date.now()}-${this.requestCounter++}`;
    return new Promise((resolve, reject) => {
      this.pending.set(requestId, { resolve, reject });
      try {
        this.native.call(method, requestId, JSON.stringify(payload));
      } catch (error) {
        this.pending.delete(requestId);
        reject(error instanceof Error ? error : new Error(String(error)));
      }
    });
  }
}

let installed: AndroidBluetooth | null = null;

export function installAndroidBluetooth(): void {
  const native = window.HMAndroidBluetooth;
  if (!native || installed) return;

  installed = new AndroidBluetooth(native);
  Object.defineProperty(navigator, "bluetooth", {
    configurable: true,
    value: installed,
  });
}
