import { getRememberedDeviceName, rememberDeviceName } from "./deviceNames";

describe("device names", () => {
  beforeEach(() => localStorage.clear());

  it("remembers custom names by Bluetooth address", () => {
    rememberDeviceName("AA:BB:CC:DD:EE:FF", "  Garage battery  ");

    expect(getRememberedDeviceName("AA:BB:CC:DD:EE:FF", "B2500-1234")).toBe(
      "Garage battery",
    );
    expect(getRememberedDeviceName("00:11:22:33:44:55", "B2500-5678")).toBe(
      "B2500-5678",
    );
  });

  it("removes a custom name when an empty value is saved", () => {
    rememberDeviceName("AA:BB:CC:DD:EE:FF", "Garage battery");
    rememberDeviceName("AA:BB:CC:DD:EE:FF", "");

    expect(getRememberedDeviceName("AA:BB:CC:DD:EE:FF", "B2500-1234")).toBe(
      "B2500-1234",
    );
  });
});
