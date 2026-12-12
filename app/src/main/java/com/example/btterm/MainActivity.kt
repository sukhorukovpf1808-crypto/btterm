package com.example.btterm

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.*
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class MainActivity : AppCompatActivity() {

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val AUTH_CODE = "12041961"
        private const val ENG_CODE  = "D12041961"
        private const val SIM_CODE  = "SIM12041961"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var bt: BluetoothAdapter
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var btnConnect: Button
    private lateinit var panelPult: View
    private lateinit var panelTerm: View
    private lateinit var tvGas: TextView
    private lateinit var tvBrake: TextView
    private lateinit var tvTemp: TextView

    private var socket: BluetoothSocket? = null
    private var out: OutputStream? = null
    private var device: BluetoothDevice? = null

    @Volatile private var authorized = false
    @Volatile private var simOpen    = false
    @Volatile private var engActive  = false
    private var tempChannel = "c"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bt = getSystemService(BluetoothManager::class.java).adapter

        logView   = findViewById(R.id.log)
        scroll    = findViewById(R.id.scroll)
        input     = findViewById(R.id.input)
        btnConnect = findViewById(R.id.btnConnect)
        panelPult = findViewById(R.id.panelPult)
        panelTerm = findViewById(R.id.panelTerm)
        tvGas     = findViewById(R.id.tvGas)
        tvBrake   = findViewById(R.id.tvBrake)
        tvTemp    = findViewById(R.id.tvTemp)

        findViewById<Button>(R.id.btnDevices).setOnClickListener { pickDevice() }
        btnConnect.setOnClickListener { if (socket == null) connect() else disconnect(">> отключено\n") }
        findViewById<Button>(R.id.btnTabPult).setOnClickListener { showTab(true) }
        findViewById<Button>(R.id.btnTabTerm).setOnClickListener { showTab(false) }

        val seekGas = findViewById<SeekBar>(R.id.seekGas)
        val seekBrake = findViewById<SeekBar>(R.id.seekBrake)
        val seekTemp = findViewById<SeekBar>(R.id.seekTemp)
        seekGas.setOnSeekBarChangeListener(slider { v -> tvGas.text = "$v%"; "g$v" })
        seekBrake.setOnSeekBarChangeListener(slider { v -> tvBrake.text = "$v%"; "t$v" })
        seekTemp.setOnSeekBarChangeListener(slider { v ->
            val t = v - 20; tvTemp.text = "$t\u00b0C"; "$tempChannel$t"
        })

        findViewById<Button>(R.id.btnSim).setOnClickListener      { sendMacro("s") }
        findViewById<Button>(R.id.btnMotors).setOnClickListener   { sendMacro("m") }
        findViewById<Button>(R.id.btnRev).setOnClickListener      { sendMacro("x") }
        findViewById<Button>(R.id.btnBat).setOnClickListener      { sendMacro("v") }
        findViewById<Button>(R.id.btnStatus).setOnClickListener   { sendMacro("z") }
        findViewById<Button>(R.id.btnKtest).setOnClickListener    { sendMacro("k") }
        findViewById<Button>(R.id.btnFrzSpeed).setOnClickListener { sendMacro("i") }
        findViewById<Button>(R.id.btnFrzR).setOnClickListener     { sendMacro("o") }
        findViewById<Button>(R.id.btnFrzL).setOnClickListener     { sendMacro("l") }
        findViewById<Button>(R.id.btnTempC).setOnClickListener { tempChannel = "c"; toast("канал: ОБЕ") }
        findViewById<Button>(R.id.btnTempB).setOnClickListener { tempChannel = "cb"; toast("канал: БАТАРЕЯ") }
        findViewById<Button>(R.id.btnTempU).setOnClickListener { tempChannel = "cu"; toast("канал: УЛИЦА") }
        findViewById<Button>(R.id.btnOpenSim).setOnClickListener {
            if (!authorized) { toast("Нет сессии — подключитесь заново"); return@setOnClickListener }
            if (engActive)   { toast("Инженерка активна — выйдите (Q)"); return@setOnClickListener }
            simOpen = true; sendRaw(SIM_CODE)
        }
        findViewById<Button>(R.id.btnCloseSim).setOnClickListener {
            if (engActive) { engActive = false; sendRaw("Q") } else { simOpen = false; sendRaw("Q") }
        }
        findViewById<Button>(R.id.btnQuiet).setOnClickListener { sendMacro("q") }

        val macros = mapOf<Button, String>(
            findViewById<Button>(R.id.mHelp) to "?", findViewById<Button>(R.id.mT) to "T",
            findViewById<Button>(R.id.mK) to "K",    findViewById<Button>(R.id.mE) to "E",
            findViewById<Button>(R.id.mL) to "L",    findViewById<Button>(R.id.mG1) to "1",
            findViewById<Button>(R.id.mG2) to "2",   findViewById<Button>(R.id.mG3) to "3",
            findViewById<Button>(R.id.mX) to "X"
        )
        macros.forEach { (b, cmd) -> b.setOnClickListener {
            if (cmd == "X") { authorized = false; simOpen = false; engActive = false }
            sendMacro(cmd)
        } }
        findViewById<Button>(R.id.mEng).setOnClickListener {
            if (engActive) { toast("Инженерка уже открыта"); return@setOnClickListener }
            engActive = true; sendRaw(ENG_CODE)
        }
        findViewById<Button>(R.id.mEngOut).setOnClickListener { engActive = false; sendRaw("Q") }

        findViewById<Button>(R.id.btnSend).setOnClickListener { sendInput() }
        input.setOnEditorActionListener { _, _, _ -> sendInput(); true }

        requestPermissions()
        scope.launch { keepAlive() }
    }

    private fun showTab(pult: Boolean) {
        panelPult.visibility = if (pult) View.VISIBLE else View.GONE
        panelTerm.visibility = if (pult) View.GONE else View.VISIBLE
    }

    private fun slider(value: (Int) -> String) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {}
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) {
            val cmd = value(sb!!.progress)
            if (!simOpen) { toast("Пульт закрыт — ОТКР. ПУЛЬТ"); return }
            sendRaw(cmd)
        }
    }

    private fun sendInput() {
        val text = input.text.toString()
        if (text.isEmpty()) return
        val lf = findViewById<ToggleButton>(R.id.tglCRLF).isChecked
        sendRaw(text + if (lf) "\n" else "")
        input.text.clear()
    }

    private fun sendMacro(cmd: String) {
        if (!authorized) { toast("Нет сессии — подключитесь заново"); return }
        if (engActive)   { toast("Инженерка активна — команды пульта не пройдут"); return }
        sendRaw(cmd)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun requestPermissions() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = perms.filter {
            ActivityCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
    }

    private fun hasConnectPermission() =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun pickDevice() {
        if (!hasConnectPermission()) { requestPermissions(); return }
        if (!bt.isEnabled) { toast("Bluetooth выключен"); return }
        val paired = try { bt.bondedDevices.toList() } catch (e: SecurityException) { emptyList() }
        if (paired.isEmpty()) { toast("Нет спаренных устройств"); return }
        val sorted = paired.sortedByDescending { (it.name ?: "").contains("ГАГАРИН") }
        val names = sorted.map { it.name ?: it.address }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Спаренные устройства")
            .setItems(names) { _, which ->
                device = sorted[which]
                connect()
            }.show()
    }

    @SuppressLint("MissingPermission")
    private fun connect() {
        val dev = device ?: run { toast("Выберите устройство"); return }
        if (!hasConnectPermission()) { requestPermissions(); return }
        btnConnect.text = "Отключить"
        append(">> подключение к ${dev.name ?: dev.address}...\n", "#888")

        scope.launch {
            var s: BluetoothSocket? = null
            try {
                s = dev.createRfcommSocketToServiceRecord(SPP_UUID)
                bt.cancelDiscovery()
                s.connect()
                socket = s
                out = s.outputStream
                withContext(Dispatchers.Main) { append(">> подключено, авторизуюсь...\n", "#0a0") }
                delay(500)
                sendRaw(AUTH_CODE)
                readLoop(s.inputStream)
            } catch (e: IOException) {
                dropLink()
            } catch (e: SecurityException) {
                withContext(Dispatchers.Main) { append("!! нет BLUETOOTH_CONNECT\n", "#c00") }
            }
        }
    }

    private fun readLoop(inStream: InputStream) {
        val buf = ByteArray(1024)
        while (true) {
            val n = inStream.read(buf)
            if (n < 0) throw IOException("EOF")
            val text = String(buf, 0, n)
            runOnUiThread { noteIncoming(text); append(text, "#ccc") }
        }
    }

    private fun noteIncoming(text: String) {
        if (text.contains("=== OK ===")) {
            authorized = true
            append(">> сессия открыта (код принят)\n", "#0a0")
        }
        if (text.contains("Сессия истекла") || text.contains("Disconnected.")) {
            authorized = false; simOpen = false; engActive = false
        }
        if (text.contains("ПУЛЬТ СИМУЛЯТОРА ОТКРЫТ")) simOpen = true
        if (text.contains("Пульт ЗАКРЫТ") || text.contains("Пульт и так закрыт")) simOpen = false
        if (text.contains("=== ВЫХОД ИЗ ИНЖ. МЕНЮ ===")) engActive = false
    }

    private fun disconnect(reason: String) {
        try { socket?.close() } catch (_: IOException) {}
        socket = null; out = null
        authorized = false; simOpen = false; engActive = false
        btnConnect.text = "Подключить"
        append(reason, "#888")
    }

    private fun dropLink() = runOnUiThread {
        disconnect("!! связь потеряна — переподключите вручную\n")
    }

    private fun sendRaw(str: String) {
        val o = out ?: run { toast("Нет подключения"); return }
        scope.launch {
            try {
                o.write(str.toByteArray(Charsets.US_ASCII)); o.flush()
                withContext(Dispatchers.Main) { append("$str\n", "#fc0") }
            } catch (e: IOException) {
                withContext(Dispatchers.Main) { append("!! ошибка отправки\n", "#c00"); dropLink() }
            }
        }
    }

    private suspend fun keepAlive() {
        while (true) {
            delay(120_000)
            if (socket != null && authorized && !engActive) sendRaw("T")
        }
    }

    private fun append(text: String, color: String) {
        val safe = text.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>")
        logView.append(android.text.Html.fromHtml(
            "<font color=\"$color\">$safe</font>", android.text.Html.FROM_HTML_MODE_LEGACY))
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        try { socket?.close() } catch (_: IOException) {}
        scope.cancel()
        super.onDestroy()
    }
}
