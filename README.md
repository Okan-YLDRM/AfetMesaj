# AfetMesaj

Deprem sonrasında internet ve baz istasyonu olmadan, mesajları telefondan telefona taşıyan Android uygulaması.
TÜBİTAK 2204-A projesi "Deprem Sonrası İnternetsiz Akıllı Telefon Ağlarında Anlamsal Sıkıştırma ve
Önceliklendirmenin Kritik Mesaj İletimine Etkisi" kapsamında geliştirilmiştir (Kestel BİLSEM, 2026).

## APK indir

**[AfetMesaj-v1.0-debug.apk](https://github.com/Okan-YLDRM/AfetMesaj/raw/main/apk/AfetMesaj-v1.0-debug.apk)** (yaklaşık 16 MB, Android 7.0 ve üzeri)

Telefona yüklerken Android "bilinmeyen kaynaklardan yükleme" izni ister. Bu izin verildikten sonra uygulama kurulur.
En az iki telefona yükleyip ikisinde de **Başlat**'a basmak gerekir.

## Ne yapar?

- Kullanıcı dört durumdan birini seçer: **Enkaz altı**, **Yaralı**, **İhtiyaç**, **Güvende**. Kişi sayısını ve isteğe bağlı kısa bir not girer. Konum GPS'ten alınır.
- Mesaj, 20 bayt sabit alan ve en fazla 60 baytlık nottan oluşan bir pakete dönüştürülür (anlamsal sıkıştırma).
- Telefonlar Google Nearby Connections (`P2P_CLUSTER`) ile Bluetooth, BLE ve Wi-Fi üzerinden internetsiz bağlanır.
- Karşılaşan telefonlar depolarındaki mesajları **en acil olandan başlayarak** aktarır. Alan telefon mesajı saklar ve yeni karşılaştığı telefonlara iletir (taşı-ilet). Bir mesaj en fazla 10 telefondan geçer.
- Teknik kayıt ekranı bağlanma süresini ve gönderilen/alınan paketleri gösterir; "Ölçümleri paylaş" ile CSV olarak dışa aktarılır.

Root yetkisi, SIM kart veya ek donanım gerekmez.

## Paket biçimi

| Bayt | Alan | Açıklama |
| --- | --- | --- |
| 0 | Sürüm ve durum | Güvende 1, İhtiyaç 2, Yaralı 3, Enkaz altı 4 |
| 1–4 | Mesaj kimliği | Aynı mesajın iki kez sayılmasını önler |
| 5–8 | Zaman | Unix saniye |
| 9 | Kişi sayısı | 0–255 |
| 10–17 | Enlem ve boylam | 100.000 ile çarpılmış tam sayı |
| 18 | Sıçrama sayısı | Mesajın kaç telefondan geçtiği |
| 19 | Not uzunluğu | 0–60 |
| 20+ | Not | UTF-8, en fazla 60 bayt |

Kodlayıcı: [`PaketKodlayici.java`](app/src/main/java/com/afetag/mesaj/PaketKodlayici.java)

## Derleme

1. Android Studio ile **File → Open** seçilip bu klasör açılır.
2. Gradle eşitlemesi bittikten sonra telefon USB hata ayıklama açık olarak bağlanır ve **Run** ile yüklenir.
3. Uygulama ilk açılışta Bluetooth, yakındaki cihazlar ve konum izinlerini ister; hepsine izin verilmelidir.

En az iki telefonda **Başlat**'a basıldığında telefonlar birbirini bulur.

## İlgili depo

Simülasyon kodu ve saha ölçüm verileri: [Okan-YLDRM/afet_simulasyon](https://github.com/Okan-YLDRM/afet_simulasyon)
