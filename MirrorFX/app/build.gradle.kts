import java.net.URI
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.mirrorfx"
    compileSdk = 35
    defaultConfig { applicationId = "com.mirrorfx"; minSdk = 29; targetSdk = 35; versionCode = 1; versionName = "1.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.activity:activity-ktx:1.9.3")
    listOf("camera2", "lifecycle").forEach { implementation("androidx.camera:camera-$it:1.4.1") }
    implementation("com.google.mediapipe:tasks-vision:0.10.20")
}
// Downloads the AI models on the first build
val models by tasks.registering {
    val dir = file("src/main/assets")
    doLast {
        dir.mkdirs()
        val base = "https://storage.googleapis.com/mediapipe-models"
        mapOf("pose.task" to "$base/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task",
              "face.task" to "$base/face_landmarker/face_landmarker/float16/latest/face_landmarker.task")
            .forEach { (name, url) ->
                val out = File(dir, name)
                if (!out.exists()) {
                    val tmp = File(dir, "$name.tmp")
                    URI(url).toURL().openStream().use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    tmp.renameTo(out)
                }
            }
    }
}
tasks.named("preBuild") { dependsOn(models) }
