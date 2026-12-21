export const shareJsonFile = async (
  fileName: string,
  json: string,
): Promise<void> => {
  const androidShare = window.HMAndroidShare;
  if (androidShare) {
    window.HMAndroidDiagnostics?.log(
      `Exporting diagnostic JSON file ${fileName}`,
    );
    await new Promise<string>((resolve, reject) => {
      window.__hmAndroidShareResult = (message) =>
        message ? reject(new Error(message)) : resolve("");
      androidShare.share(fileName, json);
    });
    return;
  }

  const blob = new Blob([json], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = fileName;
  link.click();
  URL.revokeObjectURL(url);
};

declare global {
  interface Window {
    HMAndroidShare?: {
      share(fileName: string, json: string): void;
    };
    __hmAndroidShareResult?: (error: string) => void;
  }
}
