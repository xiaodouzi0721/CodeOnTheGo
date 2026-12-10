package io.github.jackwener.dsh.core.ide

import java.io.File

/**
 * 新建工程 without the (empty) IDE wizard.
 *
 * The IDE's own 新建项目 screen lists templates it expects to download; this fork ships none, so it opens
 * blank. These two templates are written from code instead: a single-Activity Android app in Java or
 * Kotlin, pinned to AGP 8.7 (the bundled Gradle 9.1.0 cannot run AGP 9.x), with the wrapper pointed at
 * the Gradle distribution that is already on the device — so a freshly created project builds offline.
 */
object NewProject {

	enum class Language(val dir: String, val title: String) {
		JAVA("java", "Empty Activity · Java"),
		KOTLIN("kotlin", "Empty Activity · Kotlin"),
	}

	/** Projects live where the IDE looks for them. */
	fun projectsRoot(): File = File("/sdcard/CodeOnTheGoProjects")
	/** 建之前先确认能写 /sdcard，否则失败会是一句含糊的 EACCES。 */
	fun canWrite(context: android.content.Context): Boolean =
		android.os.Environment.isExternalStorageManager() || projectsRoot().canWrite()

	fun create(name: String, language: Language, gradleDist: File?): Result<File> = runCatching {
		require(android.os.Environment.isExternalStorageManager()) {
			"需要「所有文件访问」权限才能写到 /sdcard/CodeOnTheGoProjects（去系统设置里允许）"
		}
		val safe = name.trim().replace(Regex("[^A-Za-z0-9_.-]"), "_")
		require(safe.isNotBlank()) { "项目名不能为空" }
		val dir = File(projectsRoot(), safe)
		if (dir.isDirectory && dir.listFiles()?.isNotEmpty() == true) {
			error("${dir.name} 已经存在且不为空")
		}
		dir.mkdirs()
		val pkg = "com.example." + safe.lowercase().replace(Regex("[^a-z0-9]"), "")
		val path = pkg.replace('.', '/')
		write(dir, "settings.gradle.kts", SETTINGS.replace("@NAME@", safe))
		write(dir, "build.gradle.kts", ROOT_BUILD)
		write(dir, "gradle.properties", GRADLE_PROPS)
		write(dir, "local.properties", "sdk.dir=" + androidSdk().path + "\n")
		write(dir, "app/build.gradle.kts", APP_BUILD.replace("@PKG@", pkg))
		write(dir, "app/src/main/AndroidManifest.xml", MANIFEST.replace("@PKG@", pkg))
		write(dir, "app/src/main/res/values/strings.xml", STRINGS.replace("@NAME@", safe))
		write(dir, "app/src/main/res/values/themes.xml", THEMES)
		write(dir, "app/src/main/res/layout/activity_main.xml", LAYOUT)
		if (language == Language.KOTLIN) {
			write(dir, "app/src/main/java/$path/MainActivity.kt", KOTLIN_ACTIVITY.replace("@PKG@", pkg))
		} else {
			write(dir, "app/src/main/java/$path/MainActivity.java", JAVA_ACTIVITY.replace("@PKG@", pkg))
		}
		write(dir, "gradle/wrapper/gradle-wrapper.properties", wrapper(gradleDist))
		dir
	}

	private fun write(dir: File, rel: String, text: String) {
		val f = File(dir, rel)
		f.parentFile?.mkdirs()
		// 模板字符串以换行开头，直接写下去会让 XML 声明不在第一行（AAPT 直接报非法），统一 trimIndent。
		f.writeText(text.trimIndent())
	}

	private fun androidSdk(): File = File("/data/data/com.itsaky.androidide.dshstudio/files/home/android-sdk")

	/** `distributionUrl` for the Gradle already on this device, so the first build needs no download. */
	private fun wrapper(dist: File?): String = buildString {
		appendLine("distributionBase=GRADLE_USER_HOME")
		appendLine("distributionPath=wrapper/dists")
		appendLine("zipStoreBase=GRADLE_USER_HOME")
		appendLine("zipStorePath=wrapper/dists")
		appendLine("distributionUrl=" + (dist?.takeIf { it.isFile }?.let { "file\\://" + it.path }
			?: "https\\://services.gradle.org/distributions/gradle-9.1.0-bin.zip"))
	}

	private const val SETTINGS = """
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "@NAME@"
include(":app")
"""

	private const val ROOT_BUILD = """
plugins {
    id("com.android.application") version "8.7.3" apply false
}
"""

	private const val GRADLE_PROPS = """
org.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8
android.useAndroidX=true
android.nonTransitiveRClass=true
# 这台机器上 aapt2 只能用 SDK 自带的原生版（maven 下的是 linux ELF，跑不起来）
android.aapt2FromMavenOverride=/data/data/com.itsaky.androidide.dshstudio/files/home/android-sdk/build-tools/36.0.0/aapt2
"""

	private const val APP_BUILD = """
plugins { id("com.android.application") }

android {
    namespace = "@PKG@"
    compileSdk = 36
    defaultConfig {
        applicationId = "@PKG@"
        minSdk = 28
        targetSdk = 28
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// appcompat 1.7.0 会带进来两套 kotlin-stdlib（1.8.22 + jdk7/jdk8 1.6.21），类重复直接编译失败，
// 这里强制统一到同一个版本（实测过：不锁这个版本，新工程第一次构建就挂）。
dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
}

configurations.all {
    resolutionStrategy {
        force("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
        force("org.jetbrains.kotlin:kotlin-stdlib-jdk7:1.9.24")
        force("org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.9.24")
    }
}
"""

	private const val MANIFEST = """
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:label="@string/app_name" android:theme="@style/Theme.AppCompat.DayNight">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
"""

	private const val STRINGS = """
<resources><string name="app_name">@NAME@</string></resources>
"""

	private const val THEMES = """
<resources><style name="AppTheme" parent="Theme.AppCompat.DayNight" /></resources>
"""

	private const val LAYOUT = """
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent" android:layout_height="match_parent"
    android:orientation="vertical" android:gravity="center" android:padding="24dp">
    <TextView android:id="@+id/title" android:layout_width="wrap_content"
        android:layout_height="wrap_content" android:text="Hello from DSH Studio" android:textSize="20sp" />
    <Button android:id="@+id/button" android:layout_width="wrap_content"
        android:layout_height="wrap_content" android:layout_marginTop="16dp" android:text="点我" />
</LinearLayout>
"""

	private const val JAVA_ACTIVITY = """
package @PKG@;

import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {
    private int clicks = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        TextView title = findViewById(R.id.title);
        Button button = findViewById(R.id.button);
        button.setOnClickListener(v -> {
            clicks++;
            title.setText("已点击 " + clicks + " 次");
        });
    }
}
"""

	private const val KOTLIN_ACTIVITY = """
package @PKG@

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private var clicks = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val title = findViewById<TextView>(R.id.title)
        findViewById<android.widget.Button>(R.id.button).setOnClickListener {
            clicks++
            title.text = "已点击 ${'$'}clicks 次"
        }
    }
}
"""
}
