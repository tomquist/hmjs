#!/usr/bin/env python3
"""Plot and diagnose B2500 Evidence cell-voltage JSON exports."""

from __future__ import annotations

import argparse
import csv
import json
import math
import re
import statistics
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Any, Iterable

DEFAULT_OCV_CURVE: tuple[tuple[float, float], ...] = (
    (0, 2.80),
    (5, 3.15),
    (10, 3.25),
    (20, 3.29),
    (40, 3.31),
    (60, 3.32),
    (80, 3.33),
    (90, 3.35),
    (95, 3.40),
    (100, 3.45),
)


@dataclass(frozen=True)
class Sample:
    timestamp: datetime
    soc: float | None
    input_power_watts: float | None
    stored_energy_wh: float | None
    cells_mv: tuple[float, ...]


@dataclass(frozen=True)
class DeviceData:
    device_id: str
    device_name: str
    family: str
    samples: tuple[Sample, ...]


def parse_timestamp(value: str) -> datetime:
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def optional_number(value: Any) -> float | None:
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        result = float(value)
        if math.isfinite(result):
            return result
    return None


def load_export(path: Path) -> DeviceData:
    with path.open(encoding="utf-8") as source:
        payload = json.load(source)
    device = payload.get("device") or {}
    samples: list[Sample] = []
    for raw in payload.get("samples", []):
        cells = raw.get("cellVoltagesMv")
        timestamp = raw.get("timestamp")
        if not isinstance(timestamp, str) or not isinstance(cells, list):
            continue
        parsed_cells = tuple(
            value
            for cell in cells
            if (value := optional_number(cell)) is not None
        )
        if len(parsed_cells) != len(cells) or not parsed_cells:
            continue
        samples.append(
            Sample(
                timestamp=parse_timestamp(timestamp),
                soc=optional_number(raw.get("socPercent")),
                input_power_watts=optional_number(raw.get("inputPowerWatts")),
                stored_energy_wh=optional_number(raw.get("storedEnergyWh")),
                cells_mv=parsed_cells,
            )
        )
    return DeviceData(
        device_id=str(device.get("id") or "unknown"),
        device_name=str(device.get("name") or path.stem),
        family=str(device.get("family") or "unknown"),
        samples=tuple(sorted(samples, key=lambda sample: sample.timestamp)),
    )


def load_inputs(paths: Iterable[Path]) -> list[DeviceData]:
    grouped: dict[str, list[DeviceData]] = {}
    for path in paths:
        for json_path in path.glob("*.json") if path.is_dir() else (path,):
            if not json_path.is_file():
                continue
            data = load_export(json_path)
            if data.samples:
                grouped.setdefault(data.device_id, []).append(data)

    combined: list[DeviceData] = []
    for exports in grouped.values():
        sample_counts = {len(item.samples) for item in exports}
        cell_counts = {
            len(sample.cells_mv)
            for item in exports
            for sample in item.samples
        }
        if sample_counts and len(cell_counts) > 1:
            counts = ", ".join(str(count) for count in sorted(cell_counts))
            raise ValueError(
                f"{exports[0].device_name} contains inconsistent cell counts: {counts}"
            )
        all_samples = sorted(
            (
                sample
                for item in exports
                for sample in item.samples
            ),
            key=lambda sample: sample.timestamp,
        )
        unique_samples = list(
            {
                sample.timestamp: sample
                for sample in all_samples
            }.values()
        )
        combined.append(
            DeviceData(
                device_id=exports[0].device_id,
                device_name=exports[-1].device_name,
                family=exports[-1].family,
                samples=tuple(sorted(unique_samples, key=lambda item: item.timestamp)),
            )
        )
    return combined


def interpolate_curve(
    soc: float, curve: tuple[tuple[float, float], ...]
) -> float:
    if soc <= curve[0][0]:
        return curve[0][1]
    if soc >= curve[-1][0]:
        return curve[-1][1]
    for (x1, y1), (x2, y2) in zip(curve, curve[1:]):
        if x1 <= soc <= x2:
            fraction = (soc - x1) / (x2 - x1)
            return y1 + fraction * (y2 - y1)
    raise ValueError(f"SOC {soc} is outside the calibration range")


def linear_regression(
    points: list[tuple[float, float]]
) -> tuple[float, float, float | None]:
    if len(points) < 2:
        return 0.0, 0.0, None
    xs, ys = zip(*points)
    mean_x = statistics.fmean(xs)
    mean_y = statistics.fmean(ys)
    denominator = sum((x - mean_x) ** 2 for x in xs)
    if denominator == 0:
        return 0.0, mean_y, None
    slope = sum((x - mean_x) * (y - mean_y) for x, y in points) / denominator
    intercept = mean_y - slope * mean_x
    residual = sum((y - (intercept + slope * x)) ** 2 for x, y in points)
    total = sum((y - mean_y) ** 2 for y in ys)
    r_squared = 1 - residual / total if total else None
    return slope, intercept, r_squared


def spread_severity(spread_mv: float) -> str:
    if spread_mv < 20:
        return "good"
    if spread_mv < 40:
        return "observe"
    if spread_mv < 70:
        return "concerning"
    return "severe"


def diagnose(
    data: DeviceData,
    curve: tuple[tuple[float, float], ...],
) -> dict[str, Any]:
    sample_rows = []
    for sample in data.samples:
        sample_rows.append(
            {
                "timestamp": sample.timestamp.isoformat(),
                "minimumMv": min(sample.cells_mv),
                "maximumMv": max(sample.cells_mv),
                "medianMv": statistics.median(sample.cells_mv),
                "spreadMv": max(sample.cells_mv) - min(sample.cells_mv),
                "lowestCell": sample.cells_mv.index(min(sample.cells_mv)) + 1,
                "highestCell": sample.cells_mv.index(max(sample.cells_mv)) + 1,
            }
        )

    cell_diagnostics = []
    cell_count = len(data.samples[0].cells_mv)
    for cell_index in range(cell_count):
        values = [sample.cells_mv[cell_index] for sample in data.samples]
        medians = [
            statistics.median(sample.cells_mv)
            for sample in data.samples
        ]
        points = [
            (sample.soc, sample.cells_mv[cell_index] / 1000)
            for sample in data.samples
            if sample.soc is not None
        ]
        slope_v_per_soc, intercept_v, r_squared = linear_regression(points)
        deviations = [
            value - median
            for value, median in zip(values, medians)
        ]
        baseline_residual_mv = None
        if points:
            baseline_residuals = [
                sample.cells_mv[cell_index]
                - interpolate_curve(float(sample.soc), curve) * 1000
                for sample in data.samples
                if sample.soc is not None
            ]
            baseline_residual_mv = statistics.fmean(baseline_residuals)
        cell_diagnostics.append(
            {
                "cell": cell_index + 1,
                "lowestInSamples": sum(
                    sample.cells_mv.index(min(sample.cells_mv)) == cell_index
                    for sample in data.samples
                ),
                "highestInSamples": sum(
                    sample.cells_mv.index(max(sample.cells_mv)) == cell_index
                    for sample in data.samples
                ),
                "minimumMv": min(values),
                "maximumMv": max(values),
                "meanMv": statistics.fmean(values),
                "meanDeviationFromMedianMv": statistics.fmean(deviations),
                "observedRangeMv": max(values) - min(values),
                "slopeMvPerSocPercent": slope_v_per_soc * 1000,
                "slopeInterceptV": intercept_v,
                "slopeRSquared": r_squared,
                "meanResidualFromAssumedCurveMv": baseline_residual_mv,
            }
        )

    spreads = [row["spreadMv"] for row in sample_rows]
    unique_socs = {
        sample.soc
        for sample in data.samples
        if sample.soc is not None
    }
    worst_spread = max(spreads)
    worst_sample = sample_rows[spreads.index(worst_spread)]
    worst_cell = min(
        cell_diagnostics,
        key=lambda item: item["meanDeviationFromMedianMv"],
    )
    return {
        "device": {
            "id": data.device_id,
            "name": data.device_name,
            "family": data.family,
        },
        "sampleCount": len(data.samples),
        "cellCount": cell_count,
        "durationSeconds": (
            data.samples[-1].timestamp - data.samples[0].timestamp
        ).total_seconds(),
        "socRangePercent": (
            [min(unique_socs), max(unique_socs)] if unique_socs else None
        ),
        "socCoverageWarning": (
            len(unique_socs) < 5
            or (max(unique_socs) - min(unique_socs) < 20)
            if unique_socs
            else True
        ),
        "spread": {
            "minimumMv": min(spreads),
            "maximumMv": max(spreads),
            "meanMv": statistics.fmean(spreads),
            "worstTimestamp": worst_sample["timestamp"],
            "severity": spread_severity(worst_spread),
        },
        "mostConsistentlyLowCell": {
            "cell": worst_cell["cell"],
            "meanDeviationFromPackMedianMv": worst_cell[
                "meanDeviationFromMedianMv"
            ],
            "lowestInSamples": worst_cell["lowestInSamples"],
        },
        "assumedCurve": [
            {"socPercent": soc, "voltageV": voltage}
            for soc, voltage in curve
        ],
        "assumptions": [
            "Voltages are loaded terminal measurements and are not resting open-circuit voltage.",
            "Practical LiFePO4 screening thresholds: <20 mV good, 20-40 mV observe, 40-70 mV concerning, >=70 mV severe.",
            "Per-cell SOC slopes are provisional unless multiple load states and a broad SOC range are recorded.",
            "The assumed curve is a generic LiFePO4 prismatic estimate, not a calibration for this battery.",
        ],
        "cells": cell_diagnostics,
        "samples": sample_rows,
        "interpretation": [
            (
                f"Cell {worst_cell['cell']} is the lowest cell in "
                f"{worst_cell['lowestInSamples']} of {len(data.samples)} samples "
                f"and averages {abs(worst_cell['meanDeviationFromMedianMv']):.1f} "
                "mV below the pack median."
            ),
            (
                "Persistent low-cell behavior can indicate an imbalance, contact/"
                "sense-wire problem, temperature difference, or a weak cell; "
                "loaded voltage alone cannot distinguish these causes."
            ),
            (
                "Collect several loads at the same SOC and a broad 10-100% SOC "
                "trace before treating slopes or assumed-curve residuals as "
                "calibration evidence."
            ),
        ],
    }


def load_curve(path: Path | None) -> tuple[tuple[float, float], ...]:
    if path is None:
        return DEFAULT_OCV_CURVE
    with path.open(encoding="utf-8") as source:
        value = json.load(source)
    raw_points = value.get("points", value) if isinstance(value, dict) else value
    points = []
    for point in raw_points:
        if isinstance(point, dict):
            soc = optional_number(point.get("socPercent"))
            voltage = optional_number(
                point.get("voltageV") or point.get("voltage")
            )
        else:
            soc, voltage = (optional_number(item) for item in point)
        if soc is None or voltage is None:
            raise ValueError(f"Invalid calibration point: {point}")
        points.append((soc, voltage))
    points.sort()
    if len(points) < 2:
        raise ValueError("Calibration curve needs at least two points")
    return tuple(points)


def safe_name(value: str) -> str:
    return re.sub(r"[^a-z0-9_-]+", "-", value.lower()).strip("-") or "device"


def plot_data(
    data: DeviceData,
    report: dict[str, Any],
    curve: tuple[tuple[float, float], ...],
    output: Path,
) -> None:
    import matplotlib.pyplot as plt

    timestamps = [sample.timestamp for sample in data.samples]
    figure, axes = plt.subplots(2, 2, figsize=(16, 10), constrained_layout=True)
    colors = plt.colormaps["tab20"].resampled(len(data.samples[0].cells_mv))

    for cell_index in range(len(data.samples[0].cells_mv)):
        axes[0, 0].plot(
            timestamps,
            [sample.cells_mv[cell_index] for sample in data.samples],
            label=f"C{cell_index + 1}",
            color=colors(cell_index),
            linewidth=1.5,
        )
    axes[0, 0].set_title("Cell voltages over time")
    axes[0, 0].set_ylabel("Cell voltage (mV)")
    axes[0, 0].grid(alpha=0.25)
    axes[0, 0].legend(ncol=4, fontsize=7)

    spreads = [row["spreadMv"] for row in report["samples"]]
    axes[0, 1].plot(timestamps, spreads, color="#dc2626", marker=".")
    axes[0, 1].axhline(20, color="#16a34a", linestyle="--", label="20 mV")
    axes[0, 1].axhline(40, color="#f59e0b", linestyle="--", label="40 mV")
    axes[0, 1].axhline(70, color="#b91c1c", linestyle="--", label="70 mV")
    axes[0, 1].set_title("Maximum cell voltage spread")
    axes[0, 1].set_ylabel("Spread (mV)")
    axes[0, 1].grid(alpha=0.25)
    axes[0, 1].legend()

    twin = axes[1, 0].twinx()
    axes[1, 0].plot(
        timestamps,
        [sample.soc for sample in data.samples],
        color="#2563eb",
        marker=".",
        label="SOC",
    )
    twin.plot(
        timestamps,
        [sample.input_power_watts for sample in data.samples],
        color="#f59e0b",
        marker=".",
        label="Input power",
    )
    axes[1, 0].set_ylabel("SOC (%)", color="#2563eb")
    twin.set_ylabel("Input power (W)", color="#b45309")
    axes[1, 0].set_title("SOC and charging load")
    axes[1, 0].grid(alpha=0.25)

    for cell_index in range(len(data.samples[0].cells_mv)):
        points = [
            (sample.soc, sample.cells_mv[cell_index] / 1000)
            for sample in data.samples
            if sample.soc is not None
        ]
        axes[1, 1].scatter(
            [point[0] for point in points],
            [point[1] for point in points],
            s=20,
            alpha=0.65,
            color=colors(cell_index),
            label=f"C{cell_index + 1}",
        )
    soc_axis = [point[0] for point in curve]
    axes[1, 1].plot(
        soc_axis,
        [point[1] for point in curve],
        color="black",
        linestyle="--",
        linewidth=2,
        label="Assumed LiFePO4 curve",
    )
    axes[1, 1].set_title("Cell voltage against SOC")
    axes[1, 1].set_xlabel("SOC (%)")
    axes[1, 1].set_ylabel("Cell voltage (V)")
    axes[1, 1].grid(alpha=0.25)
    axes[1, 1].legend(ncol=4, fontsize=7)

    figure.suptitle(
        f"{data.device_name} cell diagnostics — "
        f"{report['spread']['severity']} spread"
    )
    figure.savefig(output, dpi=180)
    plt.close(figure)


def write_csv(data: DeviceData, report: dict[str, Any], output: Path) -> None:
    cell_count = len(data.samples[0].cells_mv)
    with output.open("w", newline="", encoding="utf-8") as destination:
        writer = csv.writer(destination)
        writer.writerow(
            [
                "timestamp",
                "soc_percent",
                "input_power_watts",
                "stored_energy_wh",
                "minimum_mv",
                "maximum_mv",
                "median_mv",
                "spread_mv",
                "lowest_cell",
                *[f"cell_{index}_mv" for index in range(1, cell_count + 1)],
            ]
        )
        for sample, summary in zip(data.samples, report["samples"]):
            writer.writerow(
                [
                    sample.timestamp.isoformat(),
                    sample.soc,
                    sample.input_power_watts,
                    sample.stored_energy_wh,
                    summary["minimumMv"],
                    summary["maximumMv"],
                    summary["medianMv"],
                    summary["spreadMv"],
                    summary["lowestCell"],
                    *sample.cells_mv,
                ]
            )


def print_summary(report: dict[str, Any]) -> None:
    spread = report["spread"]
    low_cell = report["mostConsistentlyLowCell"]
    print(f"{report['device']['name']} ({report['device']['id']})")
    print(
        f"  Samples: {report['sampleCount']}, cells: {report['cellCount']}, "
        f"SOC: {report['socRangePercent']}"
    )
    print(
        f"  Spread: min {spread['minimumMv']:.1f} mV, "
        f"mean {spread['meanMv']:.1f} mV, "
        f"max {spread['maximumMv']:.1f} mV ({spread['severity']})"
    )
    print(
        f"  Lowest cell: C{low_cell['cell']} "
        f"({low_cell['meanDeviationFromPackMedianMv']:.1f} mV from median on "
        f"average; lowest in {low_cell['lowestInSamples']} samples)"
    )
    if report["socCoverageWarning"]:
        print(
            "  Warning: too little SOC coverage for a reliable voltage-vs-SOC "
            "calibration."
        )


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Plot and diagnose B2500 Evidence JSON diagnostic exports."
    )
    parser.add_argument(
        "inputs",
        nargs="*",
        type=Path,
        default=[Path("Celldata")],
        help="JSON export file(s) or folders (default: Celldata)",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=Path("Celldata") / "analysis",
        help="Output folder (default: Celldata/analysis)",
    )
    parser.add_argument(
        "--calibration",
        type=Path,
        help="JSON calibration with points: [{socPercent: 10, voltageV: 3.25}, ...]",
    )
    args = parser.parse_args()

    curve = load_curve(args.calibration)
    devices = load_inputs(args.inputs)
    if not devices:
        parser.error("No valid diagnostic JSON samples were found")

    args.output.mkdir(parents=True, exist_ok=True)
    for device in devices:
        report = diagnose(device, curve)
        stem = f"{safe_name(device.device_name)}-{device.device_id.replace(':', '')}"
        plot_path = args.output / f"{stem}.png"
        csv_path = args.output / f"{stem}.csv"
        report_path = args.output / f"{stem}-diagnostics.json"
        plot_data(device, report, curve, plot_path)
        write_csv(device, report, csv_path)
        with report_path.open("w", encoding="utf-8") as destination:
            json.dump(report, destination, indent=2)
        print_summary(report)
        print(f"  Plot: {plot_path}")
        print(f"  Report: {report_path}")
        print(f"  CSV: {csv_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
