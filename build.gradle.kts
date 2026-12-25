import org.apache.commons.lang3.SystemUtils
import net.fabricmc.loom.task.RemapJarTask

plugins {
    idea
    java
    id("gg.essential.loom") version "0.10.0.+"
    id("dev.architectury.architectury-pack200") version "0.1.3"
    id("com.github.johnrengelman.shadow") version "8.1.1"
    kotlin("jvm")
    id("com.gorylenko.gradle-git-properties") version "2.4.2"
    // 把 Java 17 的 Via 库降级成 Java 8 字节码（游戏跑在 Java 8 上）。
    id("xyz.wagyourtail.jvmdowngrader") version "2.0.1"
}

// Constants
val baseGroup: String by project
val mcVersion: String by project
val version: String by project
val modid: String by project
val kotlin_version: String by project
val kotlin_coroutines_version: String by project
val transformerFile = file("src/main/resources/airplus_at.cfg")

// Toolchains: compile with JDK 8 (foojay auto-provisions), Gradle itself runs on JDK 17
java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(8))
}

// Minecraft / Forge configuration (Architectury Loom)
loom {
    log4jConfigs.from(file("log4j2.xml"))

    launchConfigs {
        "client" {
            property("mixin.debug", "true")
            arg("--tweakClass", "org.spongepowered.asm.launch.MixinTweaker")
        }
    }

    runConfigs {
        "client" {
            if (SystemUtils.IS_OS_MAC_OSX) {
                vmArgs.remove("-XstartOnFirstThread")
            }
            property("dev-mode", "true")
            vmArgs(
                "-Xmx4G", "-Xms4G",
                "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=50",
                "-XX:+UnlockExperimentalVMOptions",
                "-XX:G1NewSizePercent=20", "-XX:G1ReservePercent=20", "-XX:G1HeapRegionSize=32M",
                "-XX:+DisableExplicitGC", "-XX:+AlwaysPreTouch"
            )
        }
        remove(getByName("server"))
    }

    forge {
        pack200Provider.set(dev.architectury.pack200.java.Pack200Adapter())
        mixinConfig("airplus.forge.mixins.json")
        if (transformerFile.exists()) {
            println("Installing access transformer")
            accessTransformer(transformerFile)
        }
    }

    // Mixin (refmap produced by Loom, must sit inside the loom {} block)
    mixin {
        defaultRefmapName.set("airplus.mixins.refmap.json")
    }
}

// Keep resources next to classes so the dev run finds them without a moveResources hack
sourceSets.main {
    output.setResourcesDir(sourceSets.main.flatMap { it.java.classesDirectory })
}

// Repositories
repositories {
    mavenCentral()
    maven("https://repo.spongepowered.org/maven/")
    maven("https://jitpack.io/")
    // 跨版本 Via：只读 POM，不读 Gradle 模块元数据——后者声明 Java 17，
    // 而这些 jar 会在构建期被降级到 Java 8（见下方 via 配置）。
    maven("https://repo.viaversion.com") {
        metadataSources {
            mavenPom()
            artifact()
        }
    }
}

// 跨版本 Via 的库（Java 17 字节码）。游戏自带的 netty / guava / gson / log4j 不打包。
val viaPatchedJar = layout.buildDirectory.file("via/via-java8.jar")
val via: Configuration by configurations.creating {
    isTransitive = true
    exclude(group = "com.google.guava")
    exclude(group = "com.google.code.gson")
    exclude(group = "org.apache.logging.log4j")
}
jvmdg.downgradeTo.set(JavaVersion.VERSION_1_8)
jvmdg.dg(via, false)

// 构建期改写工具的源码集（独立于主源码集，用 ASM，不碰游戏类）
val injectBuild = sourceSets.create("injectBuild")

// 旧版 Via 栈（commit 5dfeb558 的 ViaVersion 4.9.4 + ViaLoadingBase），只服务 1.12.2。
// 单独编译并打包成资源里的 jar，运行时由 LegacyVia 放进隔离类加载器，与当前 Via 5 共存。
val legacyVia = sourceSets.create("legacyVia")
val legacyViaJar by tasks.registering(Jar::class) {
    archiveFileName.set("legacy-via.jar")
    destinationDirectory.set(layout.buildDirectory.dir("legacyvia"))
    from(legacyVia.output)
    dependsOn("compileLegacyViaJava", "processLegacyViaResources")
}

// Shadowed runtime dependencies
val shadowImpl: Configuration by configurations.creating {
    configurations.implementation.get().extendsFrom(this)
}

dependencies {
    minecraft("com.mojang:minecraft:1.8.9")
    mappings("de.oceanlabs.mcp:mcp_stable:22-1.8.9")
    forge("net.minecraftforge:forge:1.8.9-11.15.1.2318-1.8.9")

    // Mixin runtime (shaded) + annotation processor (newer, generates the refmap)
    shadowImpl("org.spongepowered:mixin:0.7.11-SNAPSHOT") {
        isTransitive = false
    }
    annotationProcessor("org.spongepowered:mixin:0.8.5-SNAPSHOT")

    // All runtime deps go into shadowImpl so shadowJar bundles them into the final mod jar.
    // (Mixins reference ViaVersion classes at class-transform time; if they are missing
    // from the production jar the game hard-crashes on LaunchClassLoader.)
    shadowImpl("com.jagrosh:DiscordIPC:0.4")

    shadowImpl("com.github.CCBlueX:Elixir:1.2.6") {
        exclude(module = "kotlin-stdlib")
        exclude(module = "authlib")
    }

    shadowImpl("org.knowm.xchart:xchart:3.8.8")

    shadowImpl("com.squareup.okhttp3:okhttp:5.0.0-alpha.14") {
        exclude(module = "kotlin-stdlib")
    }

    shadowImpl("org.jetbrains.kotlin:kotlin-stdlib-jdk8:${kotlin_version}")
    shadowImpl("org.jetbrains.kotlinx:kotlinx-coroutines-core:${kotlin_coroutines_version}")

    // Math library used by the weapon model renderer
    shadowImpl("org.joml:joml:1.10.5")

    shadowImpl("com.formdev:flatlaf:3.5.4")

    shadowImpl("javazoom:jlayer:1.0.1")
    shadowImpl("com.googlecode.soundlibs:mp3spi:1.9.5.4")

    shadowImpl("com.jhlabs:filters:2.0.235-1")

    // QR code rendering for the NetEase / QQ music login flows
    shadowImpl("com.google.zxing:core:3.5.1")

    // Win32 JNA（Wallpaper Engine 背景窗口抓帧）：运行时用游戏自带的 JNA 3.4.0（系统类路径），
    // 不能打包 JNA 5：旧版在父类加载器上优先加载，且 JNI 符号绑定 com.sun.jna 无法重定位。
    compileOnly("net.java.dev.jna:jna:3.4.0")

    // Nashorn (JS engine for the script system) - only available on the JDK 8 toolchain
    shadowImpl(files("libs/nashorn.jar"))

    // ── 跨版本 Via 全家（ViaVersion / ViaBackwards / ViaRewind / ViaLegacy / ViaAprilFools）──
    via("com.viaversion:viaversion-common:5.12.2")
    via("com.viaversion:viabackwards-common:5.12.2")
    via("com.viaversion:viarewind-common:4.2.0")
    via("net.raphimc:ViaLegacy:3.1.0")
    via("com.viaversion:viaaprilfools-common:4.2.3")
    // 只给降级器当类路径（解析 Via 里继承的 netty 类型）；游戏自带同版本 netty，不打进成品。
    via("io.netty:netty-all:4.0.23.Final")
    // 降级后的 jar（合并并修补过，见 viaPatchJars）参与编译（javac 8 读不了 61 版 class）并打进成品；
    // 外加 JvmDowngrader 的 Java 8 兼容桩。
    shadowImpl(files(viaPatchedJar).builtBy("viaPatchJars"))
    shadowImpl("xyz.wagyourtail.jvmdowngrader:jvmdowngrader-java-api:2.0.1:downgraded-8") {
        isTransitive = false
    }

    "injectBuildImplementation"("org.ow2.asm:asm-debug-all:5.0.3")

    // Legacy Via (1.12.2) source set: compile against the old ViaVersion stack jars (see task config below).
    "legacyViaCompileOnly"(files(
        "libs/ViaVersion-4.9.4-SNAPSHOT.jar",
        "libs/ViaBackwards-4.9.3-SNAPSHOT.jar",
        "libs/ViaRewind-3.0.7-SNAPSHOT.jar",
        "libs/ViaSnakeYaml-1.30.jar"
    ))
    "legacyViaCompileOnly"("io.netty:netty-all:4.0.23.Final")
    "legacyViaCompileOnly"("org.apache.logging.log4j:log4j-api:2.0-beta9")
}

// Legacy Via's ViaRewind platform reads Minecraft (isSword), so its compile classpath also needs the game classes,
// but never the current Via 5 jar.
tasks.named<JavaCompile>("compileLegacyViaJava") {
    dependsOn("viaPatchJars")
    classpath = files(
        "libs/ViaVersion-4.9.4-SNAPSHOT.jar",
        "libs/ViaBackwards-4.9.3-SNAPSHOT.jar",
        "libs/ViaRewind-3.0.7-SNAPSHOT.jar",
        "libs/ViaSnakeYaml-1.30.jar"
    ) + sourceSets.main.get().compileClasspath.filter { it.name != "via-java8.jar" }
}

// Tasks

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.processResources {
    filesMatching(listOf("mcmod.info", "client.properties")) {
        expand(
            mapOf(
                "version" to project.version,
                "mcversion" to mcVersion,
                "modid" to modid,
                "basePackage" to baseGroup
            )
        )
    }

    // Access transformer -> META-INF/<modid>_at.cfg (read by Forge at load time)
    rename("airplus_at.cfg", "META-INF/airplus_at.cfg")

    // Legacy Via (1.12.2): bundled as resources, extracted and loaded in an isolated class loader at runtime.
    // Stored as .dat so shadowJar does not unpack them and merge the old ViaVersion classes into the jar.
    dependsOn(legacyViaJar)
    from("libs/ViaVersion-4.9.4-SNAPSHOT.jar") {
        into("airplus/legacyvia")
        rename { "ViaVersion-4.9.4.dat" }
    }
    from("libs/ViaBackwards-4.9.3-SNAPSHOT.jar") {
        into("airplus/legacyvia")
        rename { "ViaBackwards-4.9.3.dat" }
    }
    from("libs/ViaRewind-3.0.7-SNAPSHOT.jar") {
        into("airplus/legacyvia")
        rename { "ViaRewind-3.0.7.dat" }
    }
    from("libs/ViaSnakeYaml-1.30.jar") {
        into("airplus/legacyvia")
        rename { "ViaSnakeYaml-1.30.dat" }
    }
    from(legacyViaJar) {
        into("airplus/legacyvia")
        rename { "legacy-via.dat" }
    }
}

tasks.withType<Jar> {
    archiveBaseName.set("airplus")
    manifest {
        attributes(
            "FMLCorePlugin" to "net.airplus.injection.forge.MixinLoader",
            "FMLCorePluginContainsFMLMod" to "true",
            "ForceLoadAsMod" to "true",
            "TweakClass" to "org.spongepowered.asm.launch.MixinTweaker",
            "MixinConfigs" to "airplus.forge.mixins.json",
            "ModSide" to "CLIENT",
            "FMLAT" to "airplus_at.cfg"
        )
    }
}

tasks.jar {
    archiveClassifier.set("without-deps")
    destinationDirectory.set(layout.buildDirectory.dir("intermediates"))
}

tasks.shadowJar {
    destinationDirectory.set(layout.buildDirectory.dir("intermediates"))
    archiveClassifier.set("non-obfuscated-with-deps")
    configurations = listOf(shadowImpl)
    doLast {
        configurations.forEach {
            println("Copying dependencies into mod: ${it.files}")
        }
    }
    exclude("module-info.class")
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
    exclude("META-INF/maven/**")
    exclude("META-INF/coverage/**")
    exclude("META-INF/versions/**")
    exclude("org/apache/log4j/**")
    exclude("org/apache/commons/**")
    exclude("org/junit/**")
    // JvmDowngrader 的构建期降级器（依赖 ASM 9）：运行时用不到，只要兼容桩。
    exclude("xyz/wagyourtail/jvmdg/providers/**", "META-INF/services/xyz.wagyourtail.jvmdg.*")

    // Merge duplicate META-INF/services descriptors instead of letting one jar
    // silently overwrite another (critical for coroutines / sound SPI services)
    mergeServiceFiles()
}

// ── 跨版本 Via：降级后的 jar 合并与修补（不启动游戏） ──
val viaPatchJars by tasks.registering(JavaExec::class) {
    group = "airplus-via"
    description = "把降级后的 Via jar 合并成一个，并修好 JvmDowngrader 写错的 StringBuilder.append(byte/short) 调用。"
    dependsOn("compileInjectBuildJava")
    classpath = injectBuild.runtimeClasspath
    mainClass.set("net.airplus.injectbuild.ViaJarFix")
    val inputJars = via.filter { !it.name.startsWith("netty-") }
    inputs.files(inputJars)
    outputs.file(viaPatchedJar)
    doFirst {
        setArgs(listOf(viaPatchedJar.get().asFile.absolutePath) + inputJars.files.map { it.absolutePath })
    }
}

// Final artifact: remap the shadowed jar (replaces ForgeGradle's reobf)
val remapJar by tasks.named<RemapJarTask>("remapJar") {
    archiveClassifier.set("")
    input.set(tasks.shadowJar.get().archiveFile)
    from(tasks.shadowJar)
}

tasks.assemble {
    dependsOn(remapJar)
}

gitProperties {
    failOnNoGitDirectory = false
}
