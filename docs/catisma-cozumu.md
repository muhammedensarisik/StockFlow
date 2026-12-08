# Çevrimdışı çıkış çatışması: çözüm özeti (8 Aralık 2026)

## Sorun

İki depo görevlisi internetsiz ortamda aynı ürün için çıkış yapıyor. İkisi de stoğu yeterli görüyor ama toplam çıkış, depodaki maldan fazla. İnternet gelince ne olacak?

Önceki sürümde sunucu ilk geleni kabul ediyor, sonrakini reddediyordu. Stok negatife düşmüyordu, ama görevli reddi ancak internet gelince öğreniyordu. Çevrimdışı çalışan bir uygulama için bu yeterli değildi.

## Çözümün üç parçası

### 1. Eşik ve kota

Her ürün için yönetici üç değer girer:

| Ayar | Anlamı | Varsayılan |
|---|---|---|
| Çevrimdışı saat | Bir cihazın en fazla kaç saat bağlantısız kalabileceği | 2 |
| Çıkış/saat | Bir cihazın saatte en fazla kaç adet çıkış yapabileceği | 10 |
| Rezerv % | Kimseye dağıtılmayan pay | 20 |

**Eşik = aktif cihaz sayısı × çıkış/saat × çevrimdışı saat**

- **Stok eşiğin üstündeyse (SERBEST):** cihazlar bu sürede stoğu bitiremez, kısıt gerekmez.
- **Stok eşiğin altındaysa (KOTA):** sunucu önce rezervi ayırır (stok × rezerv %, yukarı yuvarlanır). Kalan stok aktif cihazlara eşit bölünür: `pay = (stok − rezerv) / cihaz sayısı`.

Her kota süreli bir kiralamadır (çevrimdışı saat kadar). Süre dolunca sunucu kotayı geri alır. Böylece kaybolan bir telefon stoğu sonsuza kadar kilitleyemez.

**Garanti:** bir cihazın kendi kotası içindeki satışı sunucuda **asla reddedilmez**. Telefon kotayı bildiği için kotayı aşan satışı daha internetsizken engeller ve sebebini gösterir.

### 2. İki tür çıkış

| Tür | Anlamı | Stok yetmezse |
|---|---|---|
| Satış / söz | Müşteriye söz verildi, mal henüz çıkmamış olabilir | Reddedilebilir (kota içindeyse reddedilmez) |
| Fiziksel çıkış | Mal raftan fiilen çıktı | **Reddedilmez.** Stok sıfırın altına inmez; kayıtta olmayan miktar için bir **uyuşmazlık** açılır |

Gerçekleşmiş bir olayı reddetmek kayıtları gerçeklikten koparır. Bu yüzden fiziksel çıkış kabul edilir ve fark açıkça işaretlenir.

### 3. Sayım ile düzeltme

"Uyuşmazlık" ekranında görevli rafı sayıp bulduğu adedi girer. Sunucu:

- stoğu sayılan değere eşitler,
- farkı **Sayım düzeltmesi** hareketi olarak kaydeder (iz kaybolmaz),
- ürünün açık uyuşmazlıklarını kapatır,
- eski, yanlış sayıya göre verilmiş kotaları sıfırlar. Cihazlar bir sonraki eşitlemede yeni kota alır.

## Sunucuda tutarlılık nasıl korunuyor

- Ürün satırında `stock` ve `quota_total` (tüm cihazların kotalarının toplamı) birlikte tutulur. Çıkış kontrolü tek bir koşullu UPDATE ile yapılır. Veritabanı satırı kilitler, bu yüzden iki istek aynı eski değerle kontrolü geçemez:

  ```sql
  UPDATE products
  SET stock = stock - q, quota_total = quota_total - use
  WHERE id = ? AND stock - quota_total + use >= q
  ```

  Burada `use`, bu cihazın kendi kotasından kullandığı miktardır. Başka cihazların kotası "serbest stok" sayılmaz.
- Veritabanı kısıtları (CHECK) son savunma hattıdır: `0 ≤ stock` ve `0 ≤ quota_total ≤ stock`.
- Süresi dolan kotalar `DELETE ... RETURNING` ile geri alınır. Böylece aynı kota iki kez geri eklenmez.
- Önceki garantiler de korunuyor: aynı hareket iki kez gelirse etkisi bir kez olur (idempotency); aynı kimlik farklı içerikle gelirse 409 döner.

## Nasıl doğrulandı

- **Sunucu, 22 test (SQLite ve PostgreSQL 17):** kota dağıtımı, kota içindeki satışın reddedilmemesi, kotasız cihazın ayrılmış stoğu alamaması, kota süresinin dolması, eşiğin üstüne çıkınca kotanın bırakılması, fiziksel çıkışta uyuşmazlık açılması (tekrar gelen istek ikinci uyuşmazlık açmaz), sayım düzeltmesi.
- **Simülasyon testi:** 5 cihaz, 400 rastgele adım (giriş, satış, fiziksel çıkış, eşitleme, sayım, zaman ilerlemesi). Her adımda iki şart denetlenir: geçerli kota içindeki satış hiç reddedilmez, ve `0 ≤ quota_total ≤ stock`.
- **Android, 24 test:** kota bilgisinin saklanması, çevrimdışı kota aşımının engellenmesi, fiziksel çıkışın her zaman kaydedilmesi, uyuşmazlık listesinin saklanması, sayım düzeltmesinin işlenmesi.
- **Emülatör + PostgreSQL ile uçtan uca:** ekran görüntüleri `docs/ekran/` içinde.
  1. 30 adet giriş, 3 aktif cihaz (eşik 60). Telefon "KOTA · bana 8 · rezerv 6" aldı.
  2. İnternet kapalıyken 6 adet satış kabul edildi. 5 adet daha denenince telefon "Kotanız yetmez (kalan 2)" dedi.
  3. Fiziksel çıkış 9 kaydedildi. Bu sırada ikinci cihaz serbest stoktan sattı. Telefonun kotasına dokunmaya çalışınca reddedildi.
  4. İnternet gelince satış (6) onaylandı. Fiziksel çıkış (9) kabul edildi; "Kayıtlarda 7 adet eksik" uyuşmazlığı açıldı.
  5. Sayım 3 girildi: sunucu stoğu 3 oldu, +3 "Sayım düzeltmesi" kaydedildi, uyuşmazlık kapandı.

## Sınırlar (bilerek bırakılanlar)

- **Kotanın etkisi:** stok çok azsa ve cihaz sayısı fazlaysa pay sıfır olabilir. O zaman yalnızca fiziksel çıkış girilebilir. Bu bilinçli bir tercih: yoksa çakışma garantisi verilemez.
- **Ayarlar yöneticinin tahminine bağlı:** gerçek çıkış hızı girilen değeri aşarsa, serbest modda garanti biter. Telefon, son eşitlemeden bu yana çevrimdışı saat aşıldıysa "garanti yok" uyarısı gösterir.
- **Aktif cihaz:** son 7 gün içinde eşitlemiş cihazdır. Sıfırlanan bir telefon 7 gün boyunca sayılmaya devam eder ve payları küçültür. Kotası ise süresi dolunca geri alınır.
- **Sayım:** sunucunun güncel sayısıyla karşılaştırma yapılması gerektiği için internet ister.
- **Kullanıcı girişi** ve sunucudan telefona hareket geçmişi çekme henüz yok.
