import * as React from "react";
import { createRoot } from "react-dom/client";
import App from "./App";
import { installAndroidBluetooth } from "./androidBluetooth";
import "./styles.css";

installAndroidBluetooth();

const rootElement = document.getElementById("root");
if (!rootElement) throw new Error("Failed to find the root element");

const root = createRoot(rootElement);
root.render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
