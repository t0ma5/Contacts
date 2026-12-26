# ez-vcard makes these by their constructors, found by name
-keep class ezvcard.property.** { *; }
-keep class ezvcard.parameter.** { <init>(...); }
-keep enum ezvcard.VCardVersion { *; }

# Parts of it that are left out of the app
-dontwarn org.jsoup.**
-dontwarn freemarker.**
-dontwarn com.fasterxml.jackson.**
-dontwarn ezvcard.io.json.**
-dontwarn ezvcard.io.html.**
-dontwarn ezvcard.io.xml.**
