import json
import tempfile
import unittest
from pathlib import Path

from analyze_cell_data import diagnose, load_export, load_inputs, DEFAULT_OCV_CURVE


class CellDataAnalysisTests(unittest.TestCase):
    def write_export(self, path: Path) -> None:
        path.write_text(
            json.dumps(
                {
                    "schemaVersion": 1,
                    "device": {
                        "id": "AA:BB:CC:DD:EE:FF",
                        "name": "Test battery",
                        "family": "b2500",
                    },
                    "samples": [
                        {
                            "timestamp": "2026-01-01T10:00:00Z",
                            "inputPowerWatts": 75,
                            "storedEnergyWh": 250,
                            "socPercent": 11,
                            "cellVoltagesMv": [3325, 3326, 3260],
                        },
                        {
                            "timestamp": "2026-01-01T10:01:00Z",
                            "inputPowerWatts": 80,
                            "storedEnergyWh": 260,
                            "socPercent": 12,
                            "cellVoltagesMv": [3324, 3325, 3262],
                        },
                    ],
                }
            ),
            encoding="utf-8",
        )

    def test_loads_and_diagnoses_a_persistently_low_cell(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "export.json"
            self.write_export(path)

            data = load_export(path)
            report = diagnose(data, DEFAULT_OCV_CURVE)

        self.assertEqual(report["cellCount"], 3)
        self.assertEqual(report["mostConsistentlyLowCell"]["cell"], 3)
        self.assertEqual(
            report["mostConsistentlyLowCell"]["lowestInSamples"], 2
        )
        self.assertEqual(report["spread"]["maximumMv"], 66)
        self.assertTrue(report["socCoverageWarning"])

    def test_merges_multiple_exports_and_deduplicates_timestamps(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.write_export(root / "one.json")
            self.write_export(root / "two.json")

            data = load_inputs([root])

        self.assertEqual(len(data), 1)
        self.assertEqual(len(data[0].samples), 2)


if __name__ == "__main__":
    unittest.main()
