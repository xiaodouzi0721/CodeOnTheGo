rootProject.name = "markdown-previewer-plugin"

pluginManagement {
    includeBuild("../plugin-api/plugin-builder")
    repositories {
    	maven { url = uri("https://maven.aliyun.com/repository/google") }
    	maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
    	maven { url = uri("https://maven.aliyun.com/repository/google") }
    	maven { url = uri("https://maven.aliyun.com/repository/public") }
        mavenCentral()
        google()
        gradlePluginPortal()
    }
}

include(":plugin-api")
project(":plugin-api").projectDir = file("../plugin-api")
