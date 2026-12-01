// Downloads and imports of model files, checked against the catalog's sizes and SHA-256 (SPEC §20.1). Plain JVM:
// java.net.HttpURLConnection and java.io only, so it runs on the desktop and on Android as is. Knows no model by name.
dependencies {
    api(project(":core"))
}
