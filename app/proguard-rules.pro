# Keep PDFBox-Android font/encoding tables and reflection targets
-keep class com.tom_roush.** { *; }
-dontwarn com.tom_roush.**

# Keep Tesseract4Android native JNI bindings
-keep class com.googlecode.tesseract.** { *; }
-keep class com.googlecode.leptonica.** { *; }

# Keep ML Kit OCR recognizers
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# Keep Apache POI OOXML schemas & XMLBeans
-keep class org.apache.poi.** { *; }
-keep class org.apache.xmlbeans.** { *; }
-dontwarn org.apache.poi.**
-dontwarn org.apache.xmlbeans.**
-dontwarn javax.xml.**
-dontwarn org.apache.logging.log4j.**
