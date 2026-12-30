package com.jubran.naqil

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.jubran.naqil.core.PeerName
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class Peer(val name: PeerName, val service: NsdServiceInfo)

/** Finds nearby devices, shows this one to them and takes their connections. */
class Nearby(private val context: Context, private val onConnection: (Socket) -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val multicast = context.getSystemService(WifiManager::class.java)
        .createMulticastLock("naqil").apply { setReferenceCounted(false) }

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers
    /** What to type on the other device when it does not find this one. */
    val address = MutableStateFlow<String?>(null)

    private var server: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start(self: PeerName) {
        if (server != null) return
        val socket = try { ServerSocket(PeerName.DEFAULT_PORT) } catch (_: IOException) { ServerSocket(0) }
        server = socket
        thread(isDaemon = true, name = "naqil-server") {
            while (!socket.isClosed) {
                val connection = try { socket.accept() } catch (_: IOException) { break }
                onConnection(connection)
            }
        }
        runCatching { multicast.acquire() }
        _peers.value = emptyList()

        registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
        }.also {
            val info = NsdServiceInfo().apply {
                serviceName = self.encode()
                serviceType = PeerName.SERVICE_TYPE
                port = socket.localPort
            }
            runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, it) }
        }

        discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                val name = PeerName.decode(info.serviceName) ?: return
                if (name.id == self.id) return
                _peers.update { list -> (list.filterNot { it.name.id == name.id } + Peer(name, info)).sortedBy { it.name.name } }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                _peers.update { list -> list.filterNot { it.service.serviceName == info.serviceName } }
            }
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) {}
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
        }.also { runCatching { nsd.discoverServices(PeerName.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, it) } }

        fun refresh() { address.value = localAddress()?.let { if (socket.localPort == PeerName.DEFAULT_PORT) it else "$it:${socket.localPort}" } }
        refresh()
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) = refresh()
            override fun onLost(network: Network) = refresh()
        }.also { runCatching { connectivity.registerDefaultNetworkCallback(it) } }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
        networkCallback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        networkCallback = null
        runCatching { multicast.release() }
    }

    /** Blocks until connected. */
    fun connect(peer: Peer): Socket {
        val found = resolve(peer.service) ?: throw IOException("resolve")
        @Suppress("DEPRECATION")
        val hosts = if (Build.VERSION.SDK_INT >= 34) found.hostAddresses else listOfNotNull(found.host)
        val network = if (Build.VERSION.SDK_INT >= 33) found.network else null
        var problem = IOException("no address")
        for (host in hosts.sortedBy { it !is Inet4Address }) {
            try { return open(host, found.port, network) } catch (e: IOException) { problem = e }
        }
        throw problem
    }

    /** `192.168.1.5` or `192.168.1.5:50000`. */
    fun connect(address: String): Socket {
        val (host, port) = parseAddress(address) ?: throw IOException("address")
        return open(InetAddress.getByName(host), port, null)
    }

    private fun open(host: InetAddress, port: Int, network: Network?): Socket {
        // Mobile data can be the default network while Wi-Fi has no internet, so Wi-Fi is asked first.
        val wifi = network ?: wifiNetwork()
        if (wifi != null) {
            val socket = Socket()
            try {
                wifi.bindSocket(socket)
                socket.connect(InetSocketAddress(host, port), 5000)
                return socket
            } catch (_: IOException) {
                runCatching { socket.close() }
            }
        }
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), 5000)
            return socket
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiNetwork(): Network? = connectivity.allNetworks.firstOrNull {
        val capabilities = connectivity.getNetworkCapabilities(it) ?: return@firstOrNull false
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    @Suppress("DEPRECATION")
    private fun resolve(service: NsdServiceInfo): NsdServiceInfo? {
        val done = CountDownLatch(1)
        var result: NsdServiceInfo? = null
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onServiceResolved(info: NsdServiceInfo) { result = info; done.countDown() }
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) { done.countDown() }
        })
        done.await(8, TimeUnit.SECONDS)
        return result
    }

    private fun localAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .sortedByDescending { it.name.contains("wlan") || it.name.startsWith("ap") }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    companion object {
        fun parseAddress(raw: String): Pair<String, Int>? {
            val parts = raw.trim().split(':')
            val numbers = parts[0].split('.').map { it.toIntOrNull() ?: return null }
            if (numbers.size != 4 || numbers.any { it !in 0..255 } || parts.size > 2) return null
            val port = if (parts.size == 2) parts[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null else PeerName.DEFAULT_PORT
            return numbers.joinToString(".") to port
        }
    }
}
