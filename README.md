# mhr-1453'ün deposu

CloudStream 3 eklenti deposu. İki eklenti: **mhr1453+** ve **MahsunSports**.

## Eklenti: mhr1453+

Türkçe film ve dizi kaynakları. Metadata TMDb API'den gelir: logo, açıklama, oyuncular, kategoriler, puan.

| Sağlayıcı | Site |
| --- | --- |
| PowerSinema | Vixolity (IMDb kimliği ile) |
| SuperFilmIzle | superfilmizle2.icu |
| JetFilmIzle | jetfilmizle2.biz |
| HDFilmDelisi | hdfilmdelisi1.com |
| FullHDFilmizlesene | fullhdfilmizlesene.now (yalnızca film) |

## Eklenti: MahsunSports

Canlı maçlar ve TV kanalları: https://mahsunsports66.xyz/ sitesindeki veri script'i okunur. Futbol, basketbol, voleybol, tenis ve 7/24 kanallar. Yayınlar HLS (.m3u8) olarak verilir.

## Kurulum

CloudStream > Ayarlar > Eklentiler > Depo ekle:

```
https://raw.githubusercontent.com/mhr-1453/cs-mhr-1453/main/repo.json
```

Eklenti dosyaları `builds` dalında GitHub Actions ile üretilir (`plugins.json` + `mhr1453+.cs3` + `MahsunSports.cs3`).

## Geliştirme

```
gradle make makePluginsJson
```

Çıktı: `mhr1453plus/build/mhr1453+.cs3`, `mahsunsports/build/MahsunSports.cs3` ve `build/plugins.json`.
