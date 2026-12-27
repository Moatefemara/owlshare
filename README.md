<div align="center">

<img src="design/icon-512.png" width="132" alt="OWLSHARE">

# OWLSHARE

**انقل أي حاجة بين الموبايلات واللابات بأقصى سرعة. من غير نت، من غير حدود، ومن غير إعلانات.**

أندرويد 8 أو أحدث · ويندوز 10 و 11 · وأي جهاز تاني من المتصفح

<img src="docs/phone-1.png" width="19%" alt="الأجهزة القريبة"> <img src="docs/phone-2.png" width="19%" alt="اختيار الملفات"> <img src="docs/phone-3.png" width="19%" alt="النقل شغال"> <img src="docs/phone-4.png" width="19%" alt="السرعة والتفاصيل"> <img src="docs/phone-6.png" width="19%" alt="إرسال التطبيق بكود">

<img src="docs/laptop.png" width="80%" alt="OWLSHARE على ويندوز">

</div>

<div dir="rtl">

## بيعمل إيه

- **أي محتوى:** ملفات وصور وفيديو وصوت وتطبيقات وكلام ولينكات.
- **الفولدر بيتبعت زي ما هو:** من غير ضغط، وبكل اللي جواه حتى الفولدرات الفاضية.
- **من غير حدود:** لا على حجم الملف ولا على العدد.
- **تلات اتجاهات:** موبايل مع موبايل، موبايل مع لاب، ولاب مع لاب.
- **أسرع طريق لوحده:** كابل USB أو كابل نت أو وصلة واي فاي مباشرة أو الشبكة العادية، ولو فيه أكتر من طريق بيستخدمهم مع بعض.
- **بيكمّل من مكانه:** لو الاتصال اتقطع أو التطبيق اتقفل، النقل بيكمّل من نفس النقطة.
- **متشفّر:** بين الجهازين مباشرة، ورقم من 4 خانات يأكد إن اللي قدامك هو الجهاز الصح.
- **بيوصّل نفسه:** جهاز من غير التطبيق يمسح كود وينزّله منك من غير نت.
- **من المتصفح:** آيفون أو أي جهاز تاني يقدر ينزّل ويبعت من صفحة من غير ما يثبّت حاجة.

## إزاي تستخدمه

1. افتح OWLSHARE على الجهازين.
2. اختار اللي هتبعته.
3. دوس على الجهاز التاني، ووافق من عليه.

لو الجهازين مش على شبكة واحدة، افتح كود التوصيل من واحد وامسحه من التاني.

## الخصوصية

مفيش سيرفر ومفيش حساب ومفيش تتبّع. الملفات بتروح من جهاز لجهاز على طول. النقل من المتصفح بس هو اللي مش متشفّر، والتطبيق بيقول كده في مكانه.

</div>

## Building

| Part | Where | How |
|---|---|---|
| Engine for phones (Java) | `core/` | compiled into the Android app |
| Android app | `android/` | `ANDROID_HOME=… tools/android.sh` |
| Laptop program and engine (Go) | `desktop/` | `tools/desktop.sh` |
| Screens, shared by both | `ui/` | no build step |
| Tests | `tests/` | `tests/all.sh` for the engines, `.github/workflows/try.yml` for real Android and Windows |

---

<div align="center">

<img src="ui/by.png" width="130" alt="by OWLEMAR">

© 2026 OWLEMAR · Mohamed Atef Emara

</div>
