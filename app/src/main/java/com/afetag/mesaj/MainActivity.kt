package com.afetag.mesaj

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import android.content.res.ColorStateList
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.View
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * İnternetsiz afet mesajlaşma — ilk sürüm.
 *
 * Her telefon aynı anda hem "yayın yapar" (advertise) hem "arar" (discover).
 * İki telefon birbirini bulunca bağlanır ve ellerindeki tüm mesajları
 * öncelik sırasıyla (enkaz > yaralı > ihtiyaç > güvende) birbirine aktarır.
 * Böylece A ile C hiç karşılaşmasa bile, aradaki B mesajı taşıyabilir
 * (taşı-ilet / store-carry-forward).
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val SERVIS_ID = "com.afetag.mesaj"
        private const val MAKS_HOP = 10
        private const val MAKS_TEKRAR = 2
        private const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private val STRATEJI: Strategy = Strategy.P2P_CLUSTER
    }

    // Her telefona rastgele kısa bir ad: eşit adlarda bağlantı çakışmasını önler.
    private val cihazAdi = "tel-" + Random.nextInt(1000, 9999)

    private lateinit var istemci: ConnectionsClient
    private lateinit var kayitMetni: TextView

    // Ekran parçaları
    private lateinit var durumNoktasi: View
    private lateinit var durumBaslik: TextView
    private lateinit var durumDetay: TextView
    private lateinit var baslatDugmesi: MaterialButton
    private lateinit var gonderDugmesi: MaterialButton
    private lateinit var kisiMetni: TextView
    private lateinit var notAlani: EditText
    private lateinit var mesajListesi: LinearLayout
    private lateinit var mesajBasligi: TextView
    private lateinit var bosMesaj: TextView
    private lateinit var durumDugmeleri: Map<Int, MaterialButton>

    /** Kullanıcının seçtiği mesaj türü (henüz seçmediyse null). */
    private var secilenDurum: Int? = null
    private var kisiSayisi = 1

    /** Teknik kayıttaki son satırlar (ekranda en fazla 200 satır tutulur). */
    private val kayitSatirlari = ArrayDeque<String>()

    /** "5 dk önce" gibi yazıları her 30 saniyede bir tazelemek için. */
    private val zamanlayici = Handler(Looper.getMainLooper())
    private val tazele = object : Runnable {
        override fun run() {
            mesajlariGoster()
            zamanlayici.postDelayed(this, 30_000)
        }
    }

    /** Bu telefonun taşıdığı mesajlar: mesajId -> mesaj. */
    private val depo = LinkedHashMap<Int, PaketKodlayici.Mesaj>()

    /** Şu an bağlı olan telefonlar: endpointId -> ad. */
    private val bagliCihazlar = mutableMapOf<String, String>()

    /** Ölçüm: telefon bulunduğu an (bağlantı süresini hesaplamak için). */
    private val bulunmaZamani = mutableMapOf<String, Long>()

    /** Ölçüm satırları (CSV). "Ölçümleri paylaş" ile dışarı aktarılır. */
    private val olcumler = StringBuilder("olay,karsi_cihaz,deger,birim,zaman\n")

    private var calisiyor = false

    /** GPS'ten gelen en güncel konum. Başlat'a basınca sürekli güncellenir. */
    private var guncelKonum: Location? = null

    // Eski Android sürümlerinde (10 ve altı) bu dört fonksiyonun hepsi yazılmalı, yoksa uygulama çöker.
    private val konumDinleyici = object : LocationListener {
        override fun onLocationChanged(yeni: Location) {
            val eski = guncelKonum
            // Daha yeni bir konum gelirse al; aynı anda gelen iki konumdan daha hassas olanı seç.
            if (eski == null || yeni.time > eski.time + 2_000 || yeni.accuracy < eski.accuracy) {
                if (eski == null) kaydet("📍 İlk konum alındı (±${yeni.accuracy.toInt()} m, ${yeni.provider})")
                guncelKonum = yeni
            }
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Eski Android sürümleri için")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    // ---------------------------------------------------------------- yaşam döngüsü

    private val izinIstegi =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { sonuc ->
            if (sonuc.values.all { it }) {
                baslat()
            } else {
                val reddedilen = sonuc.filterValues { !it }.keys.joinToString { it.substringAfterLast('.') }
                kaydet("❌ Şu izinler verilmedi: $reddedilen")
                kaydet("   Ayarlar > Uygulamalar > Afet Mesaj > İzinler'den hepsine izin verip tekrar Başlat'a basın.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        sistemCubuklarinaYerAc()

        istemci = Nearby.getConnectionsClient(this)
        kayitMetni = findViewById(R.id.kayitMetni)
        durumNoktasi = findViewById(R.id.durumNoktasi)
        durumBaslik = findViewById(R.id.durumBaslik)
        durumDetay = findViewById(R.id.durumDetay)
        baslatDugmesi = findViewById(R.id.baslatDugmesi)
        gonderDugmesi = findViewById(R.id.gonderDugmesi)
        kisiMetni = findViewById(R.id.kisiMetni)
        notAlani = findViewById(R.id.notAlani)
        mesajListesi = findViewById(R.id.mesajListesi)
        mesajBasligi = findViewById(R.id.mesajBasligi)
        bosMesaj = findViewById(R.id.bosMesaj)
        findViewById<TextView>(R.id.cihazAdiMetni).text = "Bu telefon: $cihazAdi"

        // Başlat / Durdur
        baslatDugmesi.setOnClickListener {
            if (calisiyor) durdur() else izinIstegi.launch(gerekliIzinler())
        }

        // Dört büyük durum düğmesi: dokununca seçilir, tekrar dokununca seçim kalkar
        durumDugmeleri = mapOf(
            PaketKodlayici.ENKAZ to findViewById<MaterialButton>(R.id.dugmeEnkaz),
            PaketKodlayici.YARALI to findViewById<MaterialButton>(R.id.dugmeYarali),
            PaketKodlayici.IHTIYAC to findViewById<MaterialButton>(R.id.dugmeIhtiyac),
            PaketKodlayici.GUVENDE to findViewById<MaterialButton>(R.id.dugmeGuvende),
        )
        durumDugmeleri.forEach { (durum, dugme) ->
            dugme.setOnClickListener {
                secilenDurum = if (secilenDurum == durum) null else durum
                secimiGoster()
            }
        }

        // Kişi sayısı: − / +
        findViewById<MaterialButton>(R.id.eksiDugmesi).setOnClickListener { kisiDegistir(-1) }
        findViewById<MaterialButton>(R.id.artiDugmesi).setOnClickListener { kisiDegistir(+1) }

        // Gönder
        gonderDugmesi.setOnClickListener {
            val durum = secilenDurum ?: return@setOnClickListener
            yeniMesajOlustur(durum, kisiSayisi, notAlani.text.toString().trim())
            formuTemizle()
        }

        // Teknik kayıt: aç / kapat
        val teknikBolum = findViewById<View>(R.id.teknikBolum)
        val teknikDugmesi = findViewById<MaterialButton>(R.id.teknikDugmesi)
        teknikDugmesi.setOnClickListener {
            val acik = teknikBolum.visibility == View.VISIBLE
            teknikBolum.visibility = if (acik) View.GONE else View.VISIBLE
            teknikDugmesi.text = if (acik) "Teknik kayıt ▸" else "Teknik kaydı gizle ▾"
        }
        findViewById<MaterialButton>(R.id.paylasDugmesi).setOnClickListener { olcumleriPaylas() }

        secimiGoster()
        durumGuncelle()
        zamanlayici.postDelayed(tazele, 30_000)
    }

    override fun onDestroy() {
        zamanlayici.removeCallbacks(tazele)
        durdur()
        super.onDestroy()
    }

    /**
     * Yeni Android sürümlerinde uygulama ekranın en üstüne kadar uzanır ve içerik
     * saat/pil çubuğunun altında kalır. Bu fonksiyon üstte, altta ve klavye açıkken
     * gerektiği kadar boşluk bırakır.
     */
    private fun sistemCubuklarinaYerAc() {
        val kok = findViewById<View>(R.id.kok)
        val bosluk = (16 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(kok) { v, pencere ->
            val c = pencere.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bosluk + c.left, bosluk + c.top, bosluk + c.right, bosluk + c.bottom)
            pencere
        }
    }

    // ---------------------------------------------------------------- izinler

    private fun gerekliIzinler(): Array<String> {
        val izinler = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            izinler += Manifest.permission.BLUETOOTH_SCAN
            izinler += Manifest.permission.BLUETOOTH_ADVERTISE
            izinler += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            izinler += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        if (Build.VERSION.SDK_INT >= 37) {   // Android 17 ve üstü
            izinler += ACCESS_LOCAL_NETWORK
        }
        return izinler.toTypedArray()
    }

    // ---------------------------------------------------------------- ön kontrol

    /**
     * Nearby'yi başlatmadan önce en sık hata nedenlerini kontrol eder.
     * Bir şey eksikse ne yapılacağını kayıt alanına yazar ve false döndürür.
     */
    private fun onKontrol(): Boolean {
        kaydet("ℹ️ Cihaz: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        val gmsSurum = runCatching {
            packageManager.getPackageInfo("com.google.android.gms", 0).versionName
        }.getOrNull()
        kaydet("ℹ️ Google Play Hizmetleri: ${gmsSurum ?: "BULUNAMADI (bu telefonda Nearby çalışmaz)"}")

        var tamam = true

        val bt = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val btAcik = runCatching { bt?.isEnabled == true }.getOrDefault(false)
        if (bt == null) {
            kaydet("❌ Bu cihazda Bluetooth bulunamadı.")
            tamam = false
        } else if (!btAcik) {
            kaydet("❌ Bluetooth kapalı. Açıp tekrar Başlat'a basın.")
            tamam = false
        }

        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        if (!LocationManagerCompat.isLocationEnabled(lm)) {
            kaydet("❌ Konum kapalı. Açılan ekrandan konumu açıp tekrar Başlat'a basın.")
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            tamam = false
        }

        val wifi = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
        if (wifi != null && !wifi.isWifiEnabled) {
            kaydet("⚠️ Wi-Fi kapalı. Yalnız Bluetooth kullanılacak, aktarım yavaş olabilir.")
        }

        val eksik = gerekliIzinler().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (eksik.isNotEmpty()) {
            kaydet("❌ Eksik izin: " + eksik.joinToString { it.substringAfterLast('.') })
            tamam = false
        }
        return tamam
    }

    // ---------------------------------------------------------------- başlat / durdur

    private fun baslat() {
        if (!onKontrol()) return
        yayinBaslat(0)
        aramaBaslat(0)
        konumTakibiBaslat()
        calisiyor = true
        durumGuncelle()
    }

    private fun yayinBaslat(deneme: Int) {
        val ayar = AdvertisingOptions.Builder().setStrategy(STRATEJI).build()
        istemci.startAdvertising(cihazAdi, SERVIS_ID, baglantiGeriCagrisi, ayar)
            .addOnSuccessListener { kaydet("📡 Yayın başladı") }
            .addOnFailureListener { e ->
                if (hataKodu(e) == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) {
                    kaydet("📡 Yayın zaten açık")
                    return@addOnFailureListener
                }
                hataAcikla("Yayın", e)
                if (calisiyor && hataKodu(e) == CommonStatusCodes.INTERNAL_ERROR && deneme < MAKS_TEKRAR) {
                    kaydet("   ${deneme + 1}. kez yeniden deneniyor...")
                    istemci.stopAdvertising()
                    Handler(Looper.getMainLooper()).postDelayed({ if (calisiyor) yayinBaslat(deneme + 1) }, 2000)
                }
            }
    }

    private fun aramaBaslat(deneme: Int) {
        val ayar = DiscoveryOptions.Builder().setStrategy(STRATEJI).build()
        istemci.startDiscovery(SERVIS_ID, bulmaGeriCagrisi, ayar)
            .addOnSuccessListener { kaydet("🔍 Arama başladı") }
            .addOnFailureListener { e ->
                if (hataKodu(e) == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) {
                    kaydet("🔍 Arama zaten açık")
                    return@addOnFailureListener
                }
                hataAcikla("Arama", e)
                if (calisiyor && hataKodu(e) == CommonStatusCodes.INTERNAL_ERROR && deneme < MAKS_TEKRAR) {
                    kaydet("   ${deneme + 1}. kez yeniden deneniyor...")
                    istemci.stopDiscovery()
                    Handler(Looper.getMainLooper()).postDelayed({ if (calisiyor) aramaBaslat(deneme + 1) }, 2000)
                }
            }
    }

    private fun hataKodu(e: Exception): Int? = (e as? ApiException)?.statusCode

    /** Nearby hatasını anlaşılır Türkçe bir açıklamaya çevirir. */
    private fun hataAcikla(islem: String, e: Exception) {
        val kod = hataKodu(e)
        kaydet("❌ $islem başlamadı: ${e.message}")
        val ipucu = when (kod) {
            CommonStatusCodes.INTERNAL_ERROR ->
                "Nearby iç hatası. Sırayla deneyin: (1) Bluetooth'u kapatıp açın, " +
                    "(2) Play Store'dan 'Google Play Hizmetleri'ni güncelleyin, (3) telefonu yeniden başlatın."
            ConnectionsStatusCodes.STATUS_RADIO_ERROR ->
                "Bluetooth/Wi-Fi donanım hatası. Bluetooth'u kapatıp açın."
            ConnectionsStatusCodes.STATUS_ALREADY_HAVE_ACTIVE_STRATEGY ->
                "Başka bir mod zaten açık. Uygulamayı tamamen kapatıp yeniden açın."
            else -> null
        }
        ipucu?.let { kaydet("   → $it") }
    }

    private fun durdur() {
        if (!calisiyor) return
        istemci.stopAdvertising()
        istemci.stopDiscovery()
        istemci.stopAllEndpoints()
        konumTakibiDurdur()
        bagliCihazlar.clear()
        calisiyor = false
        kaydet("⏹ Durduruldu")
        durumGuncelle()
    }

    // ---------------------------------------------------------------- Nearby geri çağrıları

    private val bulmaGeriCagrisi = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            bulunmaZamani[endpointId] = SystemClock.elapsedRealtime()
            kaydet("👀 Bulundu: ${info.endpointName}")
            // İki telefon aynı anda birbirini çağırırsa çakışır. Kural: adı küçük olan çağırır.
            if (cihazAdi < info.endpointName) {
                istemci.requestConnection(cihazAdi, endpointId, baglantiGeriCagrisi)
                    .addOnFailureListener { kaydet("❌ Bağlantı isteği başarısız: ${it.message}") }
            }
        }

        override fun onEndpointLost(endpointId: String) {
            kaydet("👋 Kapsam dışı: $endpointId")
        }
    }

    private val baglantiGeriCagrisi = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            bulunmaZamani.putIfAbsent(endpointId, SystemClock.elapsedRealtime())
            bagliCihazlar[endpointId] = info.endpointName
            // Afet senaryosunda onay beklemeden kabul ediyoruz.
            istemci.acceptConnection(endpointId, veriGeriCagrisi)
        }

        override fun onConnectionResult(endpointId: String, sonuc: ConnectionResolution) {
            val ad = bagliCihazlar[endpointId] ?: endpointId
            if (sonuc.status.statusCode == ConnectionsStatusCodes.STATUS_OK) {
                val sure = bulunmaZamani[endpointId]?.let { SystemClock.elapsedRealtime() - it }
                kaydet("🔗 Bağlandı: $ad" + (sure?.let { " ($it ms)" } ?: ""))
                sure?.let { olcumEkle("baglanti_suresi", ad, it, "ms") }
                depodakileriGonder(endpointId)
            } else {
                bagliCihazlar.remove(endpointId)
                kaydet("❌ Bağlanamadı: $ad (kod ${sonuc.status.statusCode})")
            }
            durumGuncelle()
        }

        override fun onDisconnected(endpointId: String) {
            val ad = bagliCihazlar.remove(endpointId) ?: endpointId
            bulunmaZamani.remove(endpointId)
            kaydet("✂️ Bağlantı koptu: $ad")
            durumGuncelle()
        }
    }

    private val veriGeriCagrisi = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bayt = payload.asBytes() ?: return
            val ad = bagliCihazlar[endpointId] ?: endpointId
            val mesaj = try {
                PaketKodlayici.coz(bayt)
            } catch (e: IllegalArgumentException) {
                kaydet("⚠️ Bozuk paket ($ad): ${e.message}")
                return
            }
            olcumEkle("alinan_paket", ad, bayt.size.toLong(), "bayt")

            if (depo.containsKey(mesaj.mesajId)) return   // zaten var, tekrar sayma
            val tasinan = mesaj.birSicramaSonra()
            depo[tasinan.mesajId] = tasinan
            kaydet("📥 $ad'den yeni mesaj: $tasinan")
            if (tasinan.durum == PaketKodlayici.ENKAZ || tasinan.durum == PaketKodlayici.YARALI) titret()

            // Diğer bağlı telefonlara hemen ilet (geldiği telefon hariç).
            if (tasinan.hop < MAKS_HOP) {
                bagliCihazlar.keys.filter { it != endpointId }.forEach { gonder(it, tasinan) }
            }
            durumGuncelle()
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            // Küçük BYTES paketleri tek seferde gider; ileride dosya/ses için burası kullanılır.
        }
    }

    // ---------------------------------------------------------------- mesajlaşma

    private fun yeniMesajOlustur(durum: Int, kisi: Int, not: String) {
        val konum = sonKonum()
        val mesaj = PaketKodlayici.Mesaj(
            durum,
            Random.nextInt(),
            (System.currentTimeMillis() / 1000).toInt(),
            kisi,
            konum?.latitude ?: 0.0,
            konum?.longitude ?: 0.0,
            0,
            not
        )
        depo[mesaj.mesajId] = mesaj
        val boyut = PaketKodlayici.kodla(mesaj).size
        val konumBilgisi = when {
            konum == null -> " — konum alınamadı"
            else -> {
                val yas = (System.currentTimeMillis() - konum.time) / 1000
                " — konum ±${konum.accuracy.toInt()} m, ${yas} sn önce" +
                    if (yas > 120) " ⚠️ ESKİ KONUM (GPS sinyali yok)" else ""
            }
        }
        kaydet("📝 Oluşturuldu ($boyut bayt): $mesaj$konumBilgisi")
        bagliCihazlar.keys.forEach { gonder(it, mesaj) }
        val bilgi = if (bagliCihazlar.isEmpty())
            "Mesaj kaydedildi. Bir telefonla karşılaşınca kendiliğinden gönderilecek."
        else
            "Mesaj ${bagliCihazlar.size} telefona gönderildi."
        Toast.makeText(this, bilgi, Toast.LENGTH_LONG).show()
        durumGuncelle()
    }

    /** Depodaki tüm mesajları önce en acil olanlar gidecek şekilde gönderir. */
    private fun depodakileriGonder(endpointId: String) {
        depo.values
            .filter { it.hop < MAKS_HOP }
            .sortedByDescending { it.durum }
            .forEach { gonder(endpointId, it) }
    }

    private fun gonder(endpointId: String, mesaj: PaketKodlayici.Mesaj) {
        val bayt = PaketKodlayici.kodla(mesaj)
        val ad = bagliCihazlar[endpointId] ?: endpointId
        istemci.sendPayload(endpointId, Payload.fromBytes(bayt))
            .addOnSuccessListener { olcumEkle("gonderilen_paket", ad, bayt.size.toLong(), "bayt") }
            .addOnFailureListener { kaydet("❌ Gönderilemedi ($ad): ${it.message}") }
    }

    // ---------------------------------------------------------------- yardımcılar

    /**
     * GPS'i ve ağ konumunu 2 saniyede bir dinlemeye başlar.
     * Eskiden yalnızca getLastKnownLocation kullanılıyordu: bu, telefonun en son
     * (belki saatler önce, başka bir uygulamanın) aldığı konumu verir ve uygulama
     * hiç yeni konum istemediği için hep aynı değer geliyordu.
     */
    @SuppressLint("MissingPermission")
    private fun konumTakibiBaslat() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        for (saglayici in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (runCatching { lm.isProviderEnabled(saglayici) }.getOrDefault(false)) {
                runCatching {
                    lm.requestLocationUpdates(saglayici, 2_000L, 0f, konumDinleyici, Looper.getMainLooper())
                }
            }
        }
        kaydet("📍 Konum aranıyor… (açık havada ilk konum 30–60 sn sürebilir)")
    }

    private fun konumTakibiDurdur() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        runCatching { lm.removeUpdates(konumDinleyici) }
    }

    /** Mesaja yazılacak konum: önce canlı GPS konumu, yoksa telefonun bildiği son konum. */
    @SuppressLint("MissingPermission")
    private fun sonKonum(): Location? {
        guncelKonum?.let { return it }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return null
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { saglayici -> runCatching { lm.getLastKnownLocation(saglayici) }.getOrNull() }
            .maxByOrNull { it.time }
    }

    // ---------------------------------------------------------------- ekran

    private fun renk(id: Int) = ContextCompat.getColor(this, id)
    private fun dp(deger: Int) = (deger * resources.displayMetrics.density).toInt()

    /** Üstteki durum kartını ve mesaj listesini günceller. */
    private fun durumGuncelle() {
        val n = bagliCihazlar.size
        val (noktaRengi, baslik, detay) = when {
            !calisiyor -> Triple(R.color.kapali, "Kapalı",
                "Başlat'a bas, yakındaki telefonlar aransın. · ${depo.size} mesaj taşınıyor")
            n == 0 -> Triple(R.color.araniyor, "Aranıyor…",
                "Yakında telefon bekleniyor · ${depo.size} mesaj taşınıyor")
            else -> Triple(R.color.bagli, "Bağlı",
                "$n telefona bağlı · ${depo.size} mesaj taşınıyor")
        }
        durumNoktasi.backgroundTintList = ColorStateList.valueOf(renk(noktaRengi))
        durumBaslik.text = baslik
        durumDetay.text = detay
        baslatDugmesi.text = if (calisiyor) "DURDUR" else "BAŞLAT"
        baslatDugmesi.backgroundTintList =
            ColorStateList.valueOf(renk(if (calisiyor) R.color.durdur else R.color.guvende))
        mesajlariGoster()
    }

    /** Seçili durum düğmesini belirginleştirir, diğerlerini soluklaştırır. */
    private fun secimiGoster() {
        durumDugmeleri.forEach { (durum, dugme) ->
            val secili = secilenDurum == durum
            dugme.alpha = if (secilenDurum == null || secili) 1f else 0.35f
            dugme.strokeWidth = if (secili) dp(4) else 0
            dugme.strokeColor = ColorStateList.valueOf(renk(android.R.color.white))
        }
        val secilen = secilenDurum
        gonderDugmesi.isEnabled = secilen != null
        gonderDugmesi.alpha = if (secilen != null) 1f else 0.4f
        gonderDugmesi.text = if (secilen != null)
            "GÖNDER: ${PaketKodlayici.DURUM_ADLARI[secilen].uppercase(Locale.forLanguageTag("tr"))}"
        else "ÖNCE DURUMUNU SEÇ"
    }

    private fun kisiDegistir(fark: Int) {
        kisiSayisi = (kisiSayisi + fark).coerceIn(1, 255)
        kisiMetni.text = kisiSayisi.toString()
    }

    private fun formuTemizle() {
        secilenDurum = null
        kisiSayisi = 1
        kisiMetni.text = "1"
        notAlani.text.clear()
        notAlani.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(notAlani.windowToken, 0)
        secimiGoster()
    }

    private fun durumRengi(durum: Int) = renk(
        when (durum) {
            PaketKodlayici.ENKAZ -> R.color.enkaz
            PaketKodlayici.YARALI -> R.color.yarali
            PaketKodlayici.IHTIYAC -> R.color.ihtiyac
            else -> R.color.guvende
        }
    )

    /** Mesajları en acil olan en üstte olacak şekilde kartlar halinde gösterir. */
    private fun mesajlariGoster() {
        val sirali = depo.values.sortedWith(
            compareByDescending<PaketKodlayici.Mesaj> { it.durum }.thenByDescending { it.zaman }
        )
        mesajBasligi.text = "Mesajlar (${sirali.size})"
        bosMesaj.visibility = if (sirali.isEmpty()) View.VISIBLE else View.GONE
        mesajListesi.removeAllViews()
        sirali.take(100).forEach { mesajListesi.addView(mesajKarti(it)) }
    }

    private fun mesajKarti(m: PaketKodlayici.Mesaj): View {
        val kart = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.kart)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        // Soldaki renkli şerit: mesaj türü
        kart.addView(View(this).apply {
            setBackgroundColor(durumRengi(m.durum))
            layoutParams = LinearLayout.LayoutParams(dp(6), ViewGroup.LayoutParams.MATCH_PARENT)
        })
        val icerik = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun yazi(metin: String, boyut: Float, renkId: Int, kalin: Boolean = false, renkDegeri: Int? = null) =
            TextView(this).apply {
                text = metin
                textSize = boyut
                setTextColor(renkDegeri ?: renk(renkId))
                if (kalin) setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
        val tur = m.durumAdi().uppercase(Locale.forLanguageTag("tr"))
        icerik.addView(yazi("$tur · ${m.kisiSayisi} kişi", 17f, 0, kalin = true, renkDegeri = durumRengi(m.durum)))
        if (m.not.isNotBlank()) icerik.addView(yazi(m.not, 15f, R.color.metin))
        val kaynak = if (m.hop == 0) "Bu telefondan gönderildi" else "${m.hop} sıçramada geldi"
        icerik.addView(yazi("${neZamanOnce(m.zaman)} · $kaynak", 13f, R.color.ikincil))
        val konum = if (m.enlem == 0.0 && m.boylam == 0.0) "Konum yok"
            else String.format(Locale.ROOT, "Konum: %.5f, %.5f", m.enlem, m.boylam)
        icerik.addView(yazi(konum, 13f, R.color.ikincil))
        kart.addView(icerik)
        return kart
    }

    private fun neZamanOnce(zaman: Int): String {
        val fark = System.currentTimeMillis() / 1000 - zaman
        return when {
            fark < 60 -> "Az önce"
            fark < 3600 -> "${fark / 60} dk önce"
            else -> "${fark / 3600} sa ${(fark % 3600) / 60} dk önce"
        }
    }

    /** Kritik bir mesaj gelince telefonu iki kez titretir. */
    @Suppress("DEPRECATION")
    private fun titret() {
        val titresim: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        if (titresim == null || !titresim.hasVibrator()) return
        val desen = longArrayOf(0, 350, 150, 350)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            titresim.vibrate(VibrationEffect.createWaveform(desen, -1))
        else
            titresim.vibrate(desen, -1)
    }

    private fun kaydet(satir: String) {
        val saat = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        kayitSatirlari.addLast("$saat  $satir")
        while (kayitSatirlari.size > 200) kayitSatirlari.removeFirst()
        kayitMetni.text = kayitSatirlari.joinToString("\n")
    }

    private fun olcumEkle(olay: String, karsi: String, deger: Long, birim: String) {
        olcumler.append("$olay,$karsi,$deger,$birim,${System.currentTimeMillis()}\n")
    }

    private fun olcumleriPaylas() {
        val gonderim = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Ölçümler $cihazAdi")
            putExtra(Intent.EXTRA_TEXT, olcumler.toString())
        }
        startActivity(Intent.createChooser(gonderim, "Ölçümleri paylaş"))
    }
}
