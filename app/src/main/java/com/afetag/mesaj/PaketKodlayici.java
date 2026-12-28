package com.afetag.mesaj;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Afet mesajlarını küçük bir ikili pakete çevirir ve geri çözer.
 * Android'e bağımlı değildir: aynı dosya telefonda da bilgisayarda da çalışır.
 *
 * Paket formatı (büyük-endian, toplam 20 + n bayt):
 *  0      : sürüm (üst 4 bit) | durum (alt 4 bit)
 *  1-4    : mesaj kimliği (int)          -> aynı mesajın iki kez sayılmasını önler
 *  5-8    : zaman (Unix saniye, int)
 *  9      : kişi sayısı (0-255)
 *  10-13  : enlem  x 100000 (int)        -> ~1 metre hassasiyet
 *  14-17  : boylam x 100000 (int)
 *  18     : sıçrama (hop) sayısı         -> kaç telefondan geçtiği
 *  19     : not uzunluğu n (0-60)
 *  20..   : not (UTF-8, en fazla 60 bayt)
 */
public final class PaketKodlayici {

    public static final int SURUM = 1;
    public static final int SABIT_BOYUT = 20;
    public static final int MAKS_NOT_BAYT = 60;

    /** Durum kodları. Sayı büyüdükçe öncelik artar. */
    public static final int GUVENDE = 1;
    public static final int IHTIYAC = 2;
    public static final int YARALI = 3;
    public static final int ENKAZ = 4;

    public static final String[] DURUM_ADLARI = {"?", "Güvende", "İhtiyaç", "Yaralı", "Enkaz altı"};

    private PaketKodlayici() {}

    /** Tek bir afet mesajı. */
    public static final class Mesaj {
        public final int durum;
        public final int mesajId;
        public final int zaman;
        public final int kisiSayisi;
        public final double enlem;
        public final double boylam;
        public final int hop;
        public final String not;

        public Mesaj(int durum, int mesajId, int zaman, int kisiSayisi,
                     double enlem, double boylam, int hop, String not) {
            this.durum = durum;
            this.mesajId = mesajId;
            this.zaman = zaman;
            this.kisiSayisi = kisiSayisi;
            this.enlem = enlem;
            this.boylam = boylam;
            this.hop = hop;
            this.not = not == null ? "" : not;
        }

        /** Bir telefondan geçince sıçrama sayısını bir artırılmış kopyasını döndürür. */
        public Mesaj birSicramaSonra() {
            return new Mesaj(durum, mesajId, zaman, kisiSayisi, enlem, boylam, Math.min(hop + 1, 255), not);
        }

        public String durumAdi() {
            return durum >= 1 && durum < DURUM_ADLARI.length ? DURUM_ADLARI[durum] : "?";
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT,
                    "[%s] %d kişi @ %.5f,%.5f | %d sıçrama | not: \"%s\"",
                    durumAdi(), kisiSayisi, enlem, boylam, hop, not);
        }
    }

    /** Mesajı bayt dizisine çevirir. */
    public static byte[] kodla(Mesaj m) {
        if (m.durum < 0 || m.durum > 15) throw new IllegalArgumentException("durum 0-15 olmalı");
        byte[] notBayt = utf8Kirp(m.not, MAKS_NOT_BAYT);
        ByteBuffer b = ByteBuffer.allocate(SABIT_BOYUT + notBayt.length);
        b.put((byte) ((SURUM << 4) | (m.durum & 0x0F)));
        b.putInt(m.mesajId);
        b.putInt(m.zaman);
        b.put((byte) Math.max(0, Math.min(255, m.kisiSayisi)));
        b.putInt((int) Math.round(m.enlem * 100000));
        b.putInt((int) Math.round(m.boylam * 100000));
        b.put((byte) Math.max(0, Math.min(255, m.hop)));
        b.put((byte) notBayt.length);
        b.put(notBayt);
        return b.array();
    }

    /** Bayt dizisini mesaja çevirir. Bozuk paket gelirse IllegalArgumentException atar. */
    public static Mesaj coz(byte[] veri) {
        if (veri == null || veri.length < SABIT_BOYUT) throw new IllegalArgumentException("paket çok kısa");
        ByteBuffer b = ByteBuffer.wrap(veri);
        int ilk = b.get() & 0xFF;
        int surum = ilk >> 4;
        if (surum != SURUM) throw new IllegalArgumentException("bilinmeyen sürüm: " + surum);
        int durum = ilk & 0x0F;
        int mesajId = b.getInt();
        int zaman = b.getInt();
        int kisi = b.get() & 0xFF;
        double enlem = b.getInt() / 100000.0;
        double boylam = b.getInt() / 100000.0;
        int hop = b.get() & 0xFF;
        int n = b.get() & 0xFF;
        if (n > MAKS_NOT_BAYT || veri.length != SABIT_BOYUT + n) throw new IllegalArgumentException("not uzunluğu tutarsız");
        byte[] notBayt = new byte[n];
        b.get(notBayt);
        return new Mesaj(durum, mesajId, zaman, kisi, enlem, boylam, hop, new String(notBayt, StandardCharsets.UTF_8));
    }

    /** Metni, Türkçe karakterleri ortadan bölmeden en fazla maks bayta kırpar. */
    static byte[] utf8Kirp(String s, int maks) {
        byte[] tam = s.getBytes(StandardCharsets.UTF_8);
        if (tam.length <= maks) return tam;
        int son = maks;
        // UTF-8 devam baytları 10xxxxxx biçimindedir; bir karakterin ortasında kesmemek için geri git.
        while (son > 0 && (tam[son] & 0xC0) == 0x80) son--;
        return Arrays.copyOf(tam, son);
    }
}
