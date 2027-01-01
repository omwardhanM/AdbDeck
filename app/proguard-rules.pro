# AdbDeck uses zero reflection.
# Conscrypt ships legacy KitKat/pre-KitKat adapters unreachable on minSdk 24+.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl
