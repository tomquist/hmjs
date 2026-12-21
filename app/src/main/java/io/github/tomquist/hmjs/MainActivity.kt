package io.github.tomquist.hmjs

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ConsoleMessage
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.util.Log
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val CLIENT_CHARACTERISTIC_CONFIG_UUID: UUID =
    UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    lateinit var bridge: AndroidBluetoothBridge
        private set
    private val bluetoothScanLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            bridge.onScanActivityResult(
                result.data?.getStringExtra(BluetoothScanActivity.EXTRA_ADDRESS),
                result.data?.getStringExtra(BluetoothScanActivity.EXTRA_NAME),
                result.data?.getStringExtra(BluetoothScanActivity.EXTRA_ERROR),
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagnosticLog.currentContext = applicationContext
        DiagnosticLog.record("B2500 Evidence activity starting")
        webView = WebView(this).also {
            setContentView(it)
        }
        bridge = AndroidBluetoothBridge(this, webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                Log.e(
                    LOG_TAG,
                    "WebView error for ${request.url}: ${error.errorCode} ${error.description}",
                )
                DiagnosticLog.record(
                    "WebView error for ${request.url}: ${error.errorCode} ${error.description}",
                )
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                val level = when (message.messageLevel()) {
                    ConsoleMessage.MessageLevel.ERROR -> Log.ERROR
                    ConsoleMessage.MessageLevel.WARNING -> Log.WARN
                    ConsoleMessage.MessageLevel.DEBUG -> Log.DEBUG
                    else -> Log.INFO
                }
                Log.println(
                    level,
                    LOG_TAG,
                    "${message.message()} (${message.sourceId()}:${message.lineNumber()})",
                )
                DiagnosticLog.record(
                    "WebView ${message.messageLevel()}: ${message.message()} " +
                        "(${message.sourceId()}:${message.lineNumber()})",
                )
                return true
            }
        }
        val shareBridge = AndroidShareBridge(this)
        webView.addJavascriptInterface(shareBridge, "HMAndroidShare")
        webView.addJavascriptInterface(shareBridge, "HMAndroidDiagnostics")
        webView.addJavascriptInterface(bridge, "HMAndroidBluetooth")
        webView.loadUrl("file:///android_asset/www/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        bridge.onRequestPermissionsResult(requestCode, grantResults)
    }

    override fun onDestroy() {
        bridge.close()
        webView.destroy()
        super.onDestroy()
    }

    fun evaluateJavascript(script: String) {
        webView.evaluateJavascript(script, null)
    }

    fun startBluetoothScan(options: String) {
        bluetoothScanLauncher.launch(
            android.content.Intent(this, BluetoothScanActivity::class.java)
                .putExtra(BluetoothScanActivity.EXTRA_OPTIONS, options),
        )
    }

    companion object {
        private const val LOG_TAG = "B2500Evidence"
    }
}

class AndroidBluetoothBridge(
    private val activity: Activity,
    private val webView: WebView,
) {
    private data class PendingPermission(
        val requestId: String,
        val options: JSONObject,
    )

    private data class PendingGattOperation(
        val requestId: String,
        val type: String,
    )

    private data class FoundDevice(
        val device: BluetoothDevice,
        val name: String,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val bluetoothManager =
        activity.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter = bluetoothManager.adapter
    private val devices = mutableMapOf<String, BluetoothDevice>()
    private val gatts = mutableMapOf<String, BluetoothGatt>()
    private var pendingPermission: PendingPermission? = null
    private var pendingConnectRequest: String? = null
    private var pendingGattOperation: PendingGattOperation? = null

    private var scanRequestId: String? = null
    private var scanOptions: JSONObject? = null
    private var scanDialog: AlertDialog? = null
    private var scanAdapter: android.widget.ArrayAdapter<String>? = null
    private val scanResults = linkedMapOf<String, FoundDevice>()
    private val scanTimeout = Runnable {
        if (scanResults.isEmpty()) {
            finishScanWithError("No Marstek device was found. Make sure Bluetooth is enabled and the device is nearby.")
        } else {
            try {
                adapter.bluetoothLeScanner?.stopScan(scanCallback)
            } catch (_: SecurityException) {
                // The scan will also stop when its permission is revoked.
            }
        }
    }

    @JavascriptInterface
    fun call(method: String, requestId: String, payload: String) {
        val options = try {
            JSONObject(payload)
        } catch (error: Exception) {
            reject(requestId, "Invalid native bridge payload: ${error.message}")
            return
        }

        handler.post {
            when (method) {
                "requestDevice" -> requestDevice(requestId, options)
                "connect" -> connect(requestId, options)
                "getPrimaryService" -> getPrimaryService(requestId, options)
                "getCharacteristic" -> getCharacteristic(requestId, options)
                "startNotifications" -> setNotifications(requestId, options, true)
                "stopNotifications" -> setNotifications(requestId, options, false)
                "writeValue" -> writeValue(requestId, options)
                "disconnect" -> disconnect(requestId, options)
                else -> reject(requestId, "Unknown Android Bluetooth method: $method")
            }
        }
    }

    private fun requestDevice(requestId: String, options: JSONObject) {
        if (scanRequestId != null) {
            reject(requestId, "A Bluetooth scan is already in progress")
            return
        }
        if (!adapter.isEnabled) {
            reject(requestId, "Bluetooth is disabled. Enable Bluetooth in Android settings and try again.")
            return
        }

        val permissions = requiredPermissions()
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            pendingPermission = PendingPermission(requestId, options)
            ActivityCompat.requestPermissions(activity, missing.toTypedArray(), PERMISSION_REQUEST_CODE)
            return
        }
        startScan(requestId, options)
    }

    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray) {
        if (requestCode != PERMISSION_REQUEST_CODE) return
        val pending = pendingPermission ?: return
        pendingPermission = null
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            startScan(pending.requestId, pending.options)
        } else {
            reject(pending.requestId, "Bluetooth permission was not granted")
        }
    }

    private fun startScan(requestId: String, options: JSONObject) {
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            reject(requestId, "Bluetooth Low Energy scanning is unavailable")
            return
        }

        scanRequestId = requestId
        scanOptions = options
        DiagnosticLog.record("Opening continuous scan screen")
        (activity as? MainActivity)?.startBluetoothScan(options.toString())
            ?: finishScanWithError("Continuous scan screen is unavailable")
    }

    fun onScanActivityResult(address: String?, name: String?, error: String?) {
        val requestId = scanRequestId ?: return
        if (address != null) {
            try {
                val device = adapter.getRemoteDevice(address)
                devices[address] = device
                resolve(
                    requestId,
                    JSONObject()
                        .put("id", address)
                        .put("name", name ?: device.name ?: "Unknown device")
                        .toString(),
                )
            } catch (failure: IllegalArgumentException) {
                reject(requestId, "Invalid Bluetooth device address: $address")
            }
        } else {
            reject(requestId, error ?: "No Bluetooth device selected")
        }
        stopScanning()
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            addScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach(::addScanResult)
        }

        override fun onScanFailed(errorCode: Int) {
            finishScanWithError("Bluetooth scan failed (Android error $errorCode)")
        }
    }

    private fun addScanResult(result: ScanResult) {
        val requestId = scanRequestId ?: return
        val device = result.device
        val name = try {
            result.scanRecord?.deviceName ?: device.name
        } catch (_: SecurityException) {
            null
        }
        if (!matchesFilters(name, scanOptions)) return
        if (scanResults.containsKey(device.address)) return

        val displayName = name?.takeIf(String::isNotBlank) ?: "Unknown device"
        scanResults[device.address] = FoundDevice(device, displayName)
        handler.post {
            if (scanRequestId != requestId) return@post
            scanAdapter?.add("$displayName  (${device.address})")
        }
    }

    private fun matchesFilters(name: String?, options: JSONObject?): Boolean {
        if (name == null) return options?.optBoolean("acceptAllDevices", false) == true
        if (options?.optBoolean("acceptAllDevices", false) == true) return true
        val filters = options?.optJSONArray("filters") ?: return false
        for (index in 0 until filters.length()) {
            val prefix = filters.optJSONObject(index)?.optString("namePrefix") ?: continue
            if (name.startsWith(prefix)) return true
        }
        return filters.length() == 0
    }

    private fun selectScannedDevice(found: FoundDevice) {
        val requestId = scanRequestId ?: return
        devices[found.device.address] = found.device
        val response = JSONObject()
            .put("id", found.device.address)
            .put("name", found.name)
        stopScanning()
        resolve(requestId, response.toString())
    }

    private fun finishScanWithError(message: String) {
        val requestId = scanRequestId
        stopScanning()
        if (requestId != null) reject(requestId, message)
    }

    private fun stopScanning() {
        handler.removeCallbacks(scanTimeout)
        try {
            adapter.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: SecurityException) {
            // The scan has either stopped or its permission was revoked.
        }
        scanDialog?.dismiss()
        scanDialog = null
        scanAdapter = null
        scanRequestId = null
        scanOptions = null
    }

    private fun connect(requestId: String, options: JSONObject) {
        val deviceId = options.optString("deviceId")
        val device = devices[deviceId]
        if (device == null) {
            reject(requestId, "The selected Bluetooth device is no longer available")
            return
        }
        if (pendingConnectRequest != null) {
            reject(requestId, "A Bluetooth connection is already in progress")
            return
        }
        pendingConnectRequest = requestId
        try {
            val gatt = device.connectGatt(activity, false, gattCallback)
            if (gatt == null) {
                pendingConnectRequest = null
                reject(requestId, "Android could not create a GATT connection")
            } else {
                gatts[deviceId] = gatt
            }
        } catch (error: SecurityException) {
            pendingConnectRequest = null
            reject(requestId, "Android denied the Bluetooth connection: ${error.message}")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                pendingConnectRequest?.let { reject(it, "Bluetooth connection failed with status $status") }
                pendingConnectRequest = null
                gatts.values.removeIf { it == gatt }
                emitDisconnect(gatt.device.address)
                gatt.close()
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> gatt.discoverServices()
                BluetoothProfile.STATE_DISCONNECTED -> {
                    pendingConnectRequest?.let { reject(it, "Device disconnected before GATT services were discovered") }
                    pendingConnectRequest = null
                    pendingGattOperation = null
                    gatts.values.removeIf { it == gatt }
                    emitDisconnect(gatt.device.address)
                    gatt.close()
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val requestId = pendingConnectRequest ?: return
            pendingConnectRequest = null
            if (status == BluetoothGatt.GATT_SUCCESS) {
                resolve(requestId, "{}")
            } else {
                reject(requestId, "Android could not discover GATT services (status $status)")
                gatt.disconnect()
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            emitNotification(gatt.device.address, characteristic.uuid, value)
        }

        @Deprecated("Android 12 and earlier")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            emitNotification(gatt.device.address, characteristic.uuid, characteristic.value ?: byteArrayOf())
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            finishGattOperation("write", status)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            finishGattOperation("descriptor", status)
        }
    }

    private fun getPrimaryService(requestId: String, options: JSONObject) {
        val gatt = gattFor(options, requestId) ?: return
        if (gatt.getService(UUID.fromString(options.optString("serviceUuid"))) == null) {
            reject(requestId, "Requested GATT service is not present on the device")
        } else {
            resolve(requestId, "{}")
        }
    }

    private fun getCharacteristic(requestId: String, options: JSONObject) {
        val service = gattFor(options, requestId)
            ?.getService(UUID.fromString(options.optString("serviceUuid")))
        val characteristic = try {
            service?.getCharacteristic(UUID.fromString(options.optString("characteristicUuid")))
        } catch (error: IllegalArgumentException) {
            reject(requestId, "Invalid characteristic UUID: ${error.message}")
            return
        }
        if (characteristic == null) {
            reject(requestId, "Requested GATT characteristic is not present on the device")
        } else {
            resolve(requestId, "{}")
        }
    }

    private fun setNotifications(requestId: String, options: JSONObject, enabled: Boolean) {
        val gatt = gattFor(options, requestId) ?: return
        val characteristic = characteristicFor(gatt, options, requestId) ?: return
        val descriptor = characteristic.getDescriptor(CLIENT_CHARACTERISTIC_CONFIG_UUID)
        if (descriptor == null) {
            reject(requestId, "The GATT characteristic has no notification descriptor")
            return
        }
        if (!beginGattOperation(requestId, "descriptor")) return
        val descriptorValue = if (enabled) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        }
        gatt.setCharacteristicNotification(characteristic, enabled)
        val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, descriptorValue) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = descriptorValue
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
        if (!accepted) {
            pendingGattOperation = null
            reject(requestId, "Android could not write the notification descriptor")
        }
    }

    private fun writeValue(requestId: String, options: JSONObject) {
        val gatt = gattFor(options, requestId) ?: return
        val characteristic = characteristicFor(gatt, options, requestId) ?: return
        val data = try {
            Base64.decode(options.optString("base64"), Base64.NO_WRAP)
        } catch (error: IllegalArgumentException) {
            reject(requestId, "Invalid byte payload: ${error.message}")
            return
        }
        if (!beginGattOperation(requestId, "write")) return
        val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic,
                data,
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
            ) == BluetoothGatt.GATT_SUCCESS
        } else {
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            characteristic.value = data
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
        if (!accepted) {
            pendingGattOperation = null
            reject(requestId, "Android could not write the command characteristic")
        }
    }

    private fun disconnect(requestId: String, options: JSONObject) {
        val gatt = gattFor(options, requestId) ?: return
        gatt.disconnect()
        resolve(requestId, "{}")
    }

    private fun gattFor(options: JSONObject, requestId: String): BluetoothGatt? {
        val gatt = gatts[options.optString("deviceId")]
        if (gatt == null) reject(requestId, "Device is not connected")
        return gatt
    }

    private fun characteristicFor(
        gatt: BluetoothGatt,
        options: JSONObject,
        requestId: String,
    ): BluetoothGattCharacteristic? {
        val characteristic = try {
            gatt.services
                .flatMap { it.characteristics }
                .firstOrNull {
                    it.uuid == UUID.fromString(options.optString("characteristicUuid"))
                }
        } catch (error: IllegalArgumentException) {
            reject(requestId, "Invalid characteristic UUID: ${error.message}")
            return null
        }
        if (characteristic == null) {
            reject(requestId, "Requested GATT characteristic is not present on the device")
        }
        return characteristic
    }

    private fun beginGattOperation(requestId: String, type: String): Boolean {
        if (pendingGattOperation != null) {
            reject(requestId, "Another GATT operation is still in progress")
            return false
        }
        pendingGattOperation = PendingGattOperation(requestId, type)
        return true
    }

    private fun finishGattOperation(type: String, status: Int) {
        val operation = pendingGattOperation ?: return
        if (operation.type != type) return
        pendingGattOperation = null
        if (status == BluetoothGatt.GATT_SUCCESS) {
            resolve(operation.requestId, "{}")
        } else {
            reject(operation.requestId, "GATT $type operation failed with status $status")
        }
    }

    private fun emitNotification(deviceId: String, characteristic: UUID, value: ByteArray) {
        val encoded = Base64.encodeToString(value, Base64.NO_WRAP)
        runJavascript(
            "window.__hmAndroidNotification && window.__hmAndroidNotification(" +
                "${JSONObject.quote(deviceId)}, ${JSONObject.quote(characteristic.toString())}, " +
                "${JSONObject.quote(encoded)});",
        )
    }

    private fun emitDisconnect(deviceId: String) {
        runJavascript(
            "window.__hmAndroidDisconnect && window.__hmAndroidDisconnect(${JSONObject.quote(deviceId)});",
        )
    }

    private fun resolve(requestId: String, value: String) {
        runJavascript(
            "window.__hmAndroidResolve && window.__hmAndroidResolve(" +
                "${JSONObject.quote(requestId)}, ${JSONObject.quote(value)});",
        )
    }

    private fun reject(requestId: String, message: String) {
        runJavascript(
            "window.__hmAndroidReject && window.__hmAndroidReject(" +
                "${JSONObject.quote(requestId)}, ${JSONObject.quote(message)});",
        )
    }

    private fun runJavascript(script: String) {
        handler.post {
            webView.evaluateJavascript(script, null)
        }
    }

    fun close() {
        stopScanning()
        gatts.values.forEach { gatt ->
            try {
                gatt.close()
            } catch (_: SecurityException) {
                // The app is shutting down.
            }
        }
        gatts.clear()
    }

    private fun requiredPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    companion object {
        private const val PERMISSION_REQUEST_CODE = 42
    }
}
