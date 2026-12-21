package io.github.tomquist.hmjs

import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class BluetoothScanActivity : AppCompatActivity() {
    data class DeviceRow(
        val device: BluetoothDevice,
        val advertisedName: String,
        val customName: String,
        var rssi: Int,
    )

    private val devices = linkedMapOf<String, DeviceRow>()
    private lateinit var adapter: DeviceAdapter
    private lateinit var summary: TextView
    private var scanner: BluetoothLeScanner? = null
    private val rememberedNames = mutableMapOf<String, String>()
    private var scanOptions = JSONObject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scanOptions = JSONObject(intent.getStringExtra(EXTRA_OPTIONS) ?: "{}")
        scanOptions.optJSONObject("rememberedNames")?.let { names ->
            names.keys().forEach { address ->
                rememberedNames[address.uppercase()] = names.optString(address)
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        root.addView(TextView(this).apply {
            text = "Scan for battery"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
        })
        summary = TextView(this).apply {
            text = "Continuously scanning nearby Bluetooth devices..."
            setPadding(0, 12, 0, 20)
        }
        root.addView(summary)
        val list = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            setOnItemClickListener { _, _, position, _ ->
                selectDevice(orderedDevices()[position])
            }
        }
        adapter = DeviceAdapter()
        list.adapter = adapter
        root.addView(list)
        root.addView(Button(this).apply {
            text = "Cancel"
            setOnClickListener { finishCanceled("No Bluetooth device selected") }
        })
        setContentView(root)

        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        scanner = manager.adapter.bluetoothLeScanner
        try {
            scanner?.startScan(scanCallback)
            DiagnosticLog.record("Continuous BLE scan started")
        } catch (error: SecurityException) {
            finishCanceled("Android denied Bluetooth scanning: ${error.message}")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = addResult(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::addResult)
        override fun onScanFailed(errorCode: Int) =
            finishCanceled("Bluetooth scan failed (Android error $errorCode)")
    }

    private fun addResult(result: ScanResult) {
        val advertisedName = try {
            result.scanRecord?.deviceName ?: result.device.name
        } catch (_: SecurityException) {
            null
        } ?: ""
        if (!matchesFilters(advertisedName)) return

        val address = result.device.address
        val existing = devices[address]
        if (existing == null) {
            devices[address] = DeviceRow(
                result.device,
                advertisedName,
                rememberedNames[address.uppercase()].orEmpty(),
                result.rssi,
            )
        } else {
            existing.rssi = result.rssi
        }
        runOnUiThread {
            summary.text =
                "Continuously scanning · ${devices.size} matching device(s) · live signal strength"
            adapter.notifyDataSetChanged()
        }
    }

    private fun matchesFilters(name: String): Boolean {
        if (scanOptions.optBoolean("acceptAllDevices", false)) return true
        val filters = scanOptions.optJSONArray("filters") ?: return false
        for (index in 0 until filters.length()) {
            val prefix = filters.optJSONObject(index)?.optString("namePrefix") ?: continue
            if (name.startsWith(prefix)) return true
        }
        return filters.length() == 0
    }

    private fun orderedDevices() = devices.values.sortedByDescending { it.rssi }

    private fun selectDevice(row: DeviceRow) {
        DiagnosticLog.record(
            "Selected BLE device ${row.customName.ifBlank { row.advertisedName }} " +
                "${row.device.address} at ${row.rssi} dBm",
        )
        setResult(
            RESULT_OK,
            Intent()
                .putExtra(EXTRA_ADDRESS, row.device.address)
                .putExtra(EXTRA_NAME, row.advertisedName.ifBlank { "Unknown device" }),
        )
        finish()
    }

    private fun finishCanceled(message: String) {
        DiagnosticLog.record(message)
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(EXTRA_ERROR, message))
        finish()
    }

    override fun onDestroy() {
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        DiagnosticLog.record("Continuous BLE scan stopped")
        super.onDestroy()
    }

    private inner class DeviceAdapter : BaseAdapter() {
        override fun getCount(): Int = devices.size
        override fun getItem(position: Int): DeviceRow = orderedDevices()[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val container = (convertView as? LinearLayout)
                ?: LinearLayout(this@BluetoothScanActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(16, 20, 16, 20)
                    addView(TextView(this@BluetoothScanActivity))
                    addView(TextView(this@BluetoothScanActivity))
                }
            val row = getItem(position)
            val displayName = row.customName.ifBlank {
                row.advertisedName.ifBlank { "Unnamed device" }
            }
            val nameView = container.getChildAt(0) as TextView
            val detailView = container.getChildAt(1) as TextView
            nameView.text = displayName
            nameView.textSize = 18f
            nameView.setTypeface(nameView.typeface, Typeface.BOLD)
            detailView.text = buildString {
                append(row.device.address)
                append(" · ")
                append(row.rssi)
                append(" dBm")
                if (row.customName.isNotBlank() && row.advertisedName.isNotBlank()) {
                    append(" · advertised as ")
                    append(row.advertisedName)
                }
            }
            return container
        }
    }

    companion object {
        const val EXTRA_OPTIONS = "options"
        const val EXTRA_ADDRESS = "address"
        const val EXTRA_NAME = "name"
        const val EXTRA_ERROR = "error"
    }
}
