# Eclipsyn Yuri Extensions

مستودع إضافات Tachimanga / Mihon (extension lib 1.6) لمصادر يوري عربية.

## الإضافة في Tachimanga

انسخ رابط المستودع:

```
https://raw.githubusercontent.com/eoull3/yuri-extensions/main/repo/index.pb
```

ثم في التطبيق: **Browse → Extensions → Extension Repos → +** والصق الرابط ثم **Add**،
حدّث القائمة وثبّت المصدر اللي تبغاه من قسم العربية.

## المصادر

- **YuriMoonSub** (عربي، NSFW): https://yurimoonsub.blogspot.com
  يجلب الأعمال والفصول والصفحات مباشرة من الموقع وقت القراءة عبر خلاصات Blogger.
  بحث وفلاتر تصنيف/حالة من وسوم الموقع.
- **Niji Translations** (عربي، NSFW): https://niji-translations.com
  مانجا يوري مترجمة؛ تُستبعد أعمال الأنمي (الفيديو) من القوائم والبحث.
- **YuriVan** (NSFW، صور فقط): https://www.yurivan.com/ar
  الصور بلغتها الأصلية (غالبًا إنجليزية)؛ العربية في الموقع طبقة نص (captions)
  لا تصل لقارئ Tachimanga. أول فتح يحتاج حل تحقق Cloudflare وبوابة العمر 18+
  من داخل التطبيق مرة واحدة.

## البناء

مشروع Gradle قياسي لإضافات Mihon. ملفات `repo/` (index.pb / index.json / apk / jar / icon)
هي المنشورة فعليًا، ويولّد الفهرس بـ `scripts/generate_index.py`.
التوقيع بمفتاح ثابت خاص؛ `signingkey.jks` و`keystore.properties` لا يُرفعان للمستودع.
