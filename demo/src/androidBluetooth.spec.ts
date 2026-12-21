import { AndroidBluetooth } from "./androidBluetooth";

interface NativeCall {
  method: string;
  payload: Record<string, unknown>;
}

function createBluetooth() {
  const calls: NativeCall[] = [];
  const bluetooth = new AndroidBluetooth({
    call(method, requestId, rawPayload) {
      calls.push({ method, payload: JSON.parse(rawPayload) });
      window.__hmAndroidResolve?.(
        requestId,
        method === "requestDevice"
          ? JSON.stringify({ id: "AA:BB:CC:DD:EE:FF", name: "Venus_E" })
          : "{}",
      );
    },
  });
  return { bluetooth, calls };
}

describe("AndroidBluetooth", () => {
  it("passes Web Bluetooth filters to the native device picker", async () => {
    const { bluetooth, calls } = createBluetooth();
    const device = await bluetooth.requestDevice({
      filters: [{ namePrefix: "Venus_" }],
      optionalServices: ["0000ff00-0000-1000-8000-00805f9b34fb"],
    });

    expect(device.id).toBe("AA:BB:CC:DD:EE:FF");
    expect(calls[0]).toEqual({
      method: "requestDevice",
      payload: expect.objectContaining({
        filters: [{ namePrefix: "Venus_" }],
        optionalServices: ["0000ff00-0000-1000-8000-00805f9b34fb"],
      }),
    });
  });

  it("connects, writes bytes, and forwards native notifications", async () => {
    const { bluetooth, calls } = createBluetooth();
    const device = await bluetooth.requestDevice({ acceptAllDevices: true });
    const server = await device.gatt?.connect();
    const service = await server?.getPrimaryService(0xff00);
    const characteristic = await service?.getCharacteristic(0xff01);
    const status = await service?.getCharacteristic(0xff02);
    const listener = jest.fn();
    status?.addEventListener("characteristicvaluechanged", listener);

    await status?.startNotifications();
    await characteristic?.writeValueWithoutResponse(new Uint8Array([1, 2, 3]));
    window.__hmAndroidNotification?.(
      device.id,
      "0000ff02-0000-1000-8000-00805f9b34fb",
      "BAUG",
    );

    expect(calls.map(({ method }) => method)).toEqual([
      "requestDevice",
      "connect",
      "getPrimaryService",
      "getCharacteristic",
      "getCharacteristic",
      "startNotifications",
      "writeValue",
    ]);
    expect(calls.at(-1)?.payload).toEqual({
      deviceId: device.id,
      characteristicUuid: "0000ff01-0000-1000-8000-00805f9b34fb",
      base64: "AQID",
    });
    expect(
      Array.from(new Uint8Array(status?.value?.buffer ?? new ArrayBuffer(0))),
    ).toEqual([4, 5, 6]);
    expect(listener).toHaveBeenCalledTimes(1);
  });
});
