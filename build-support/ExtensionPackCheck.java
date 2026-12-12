import io.github.rwml.api.Extension;
import io.github.rwml.api.ExtensionContext;
import io.github.rwml.api.ui.UiFramework;
import io.github.rwml.core.ExtensionDependencyResolver;
import io.github.rwml.core.ExtensionDescriptor;
import io.github.rwml.core.ExtensionDescriptorReader;
import io.github.rwml.core.ExtensionPackImporter;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;

/**
 * Exercises the actual RWML importer, unified client classloader, and SplitExtensionArchive reassembly.
 */
public final class ExtensionPackCheck {
    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        if (args.length >= 4 && args[0].equals("verify-split")) {
            verifySplitJoin(args[1], Path.of(args[2]), Path.of(args[3]), args.length > 4 ? Path.of(args[4]) : null);
            return;
        }
        if (args.length >= 4 && args[0].equals("verify-official-extensions")) {
            List<Path> optionalJars = new ArrayList<>();
            for (int i = 3; i < args.length; i++) {
                optionalJars.add(Path.of(args[i]));
            }
            verifyOfficialExtensions(args[1], Path.of(args[2]), optionalJars);
            return;
        }
        boolean android = args[0].equals("android");
        Path staging = Path.of(args[2]);
        Files.createDirectories(staging);
        List<ExtensionDescriptor> descriptors = new ArrayList<>();
        var result = ExtensionPackImporter.importPack(Path.of(args[1]), staging, (jar, member) -> {
            try {
                var descriptor = ExtensionDescriptorReader.read(jar);
                require("io.github.rwpp".equals(descriptor.id()), "Unexpected extension ID: " + descriptor.id());
                Path installed = staging.resolve(descriptor.id() + ".jar");
                Files.copy(jar, installed, StandardCopyOption.REPLACE_EXISTING);
                descriptors.add(ExtensionDescriptorReader.read(installed));
                return null;
            } catch (io.github.rwml.api.ExtensionException failure) {
                throw new java.io.IOException(failure);
            }
        });
        require(result.report().failed().isEmpty(), result.report().failed().toString());
        require(descriptors.size() == 1, "Pack must contain the single unified RWPP client extension");
        var resolution = new ExtensionDependencyResolver().resolve(descriptors);
        require(resolution.excluded().isEmpty(), resolution.excluded().toString());
        var order = resolution.loadOrder();
        var clientDescriptor = order.get(0);
        require(clientDescriptor.id().equals("io.github.rwpp"), "Client extension ID mismatch");
        require(clientDescriptor.version().equals(result.manifest().version()), "Pack and extension versions differ");
        require(clientDescriptor.version().equals(result.manifest().pins().get(clientDescriptor.id())), "Missing version pin");
        require(result.manifest().enabled().contains(clientDescriptor.id()), "Extension not enabled by pack");
        require(clientDescriptor.uiFramework().equals("io.github.rwpp.ui.RwppUiFramework"), "Client UI not declared");

        Path client = staging.resolve("io.github.rwpp.jar");
        verifyUnifiedArchive(client, android, clientDescriptor);
        System.out.println("PACK_OK platform=" + args[0] + " extensions=1 id=io.github.rwpp ui=client");
    }

    private static void verifyUnifiedArchive(Path client, boolean android, ExtensionDescriptor descriptor) throws Exception {
        try (ZipFile c = new ZipFile(client.toFile())) {
            require((c.getEntry("classes.dex") != null) == android, "Wrong platform DEX state");
            require(c.getEntry("io/github/rwpp/api/ApiRuntime.class") != null, "Missing ApiRuntime");
            require(c.getEntry("io/github/rwpp/ui/RwppUiFramework.class") != null, "Missing RwppUiFramework");
            require(c.getEntry("io/github/rwpp/api/aoi/accessor/PathAccessor.class") != null, "Missing AOI PathAccessor");
            var classPatches = new java.util.Properties();
            var patchEntry = c.getEntry("META-INF/rwml/class-patches.properties");
            require(patchEntry != null, "Missing class-patches.properties");
            try (var in = c.getInputStream(patchEntry)) {
                classPatches.load(in);
            }
            require(!classPatches.isEmpty(), "class-patches.properties must declare at least one patch");
            for (String patchClass : classPatches.stringPropertyNames().stream()
                    .map(classPatches::getProperty).map(String::trim).toList()) {
                require(c.getEntry(patchClass.replace('.', '/') + ".class") != null,
                        "Missing declared class patch in archive: " + patchClass);
            }
            require(c.getEntry("composeResources/io.github.rwpp.generated/drawable/logo.png") != null, "Missing client composeResources");
            require(c.getEntry("composeResources/io.github.rwpp.api.ui.aero.generated/drawable/metal.png") != null, "Missing aero composeResources");
            require(c.getEntry("composeResources/io.github.rwpp.api.ui.theme.generated/font/Valorax-lg25V.otf") != null, "Missing theme composeResources");
            if (android) {
                require(c.getEntry("org/slf4j/impl/LoggerServiceProvider.class") != null, "Android logging backend missing");
                Set<String> dex = dexClasses(c);
                require(dex.contains("Lio/github/rwpp/api/ApiRuntime;"), "ApiRuntime missing from DEX");
                require(dex.contains("Lio/github/rwpp/ui/RwppUiFramework;"), "RwppUiFramework missing from DEX");
                require(dex.contains("Lio/github/rwpp/RwppExtension;"), "RwppExtension missing from DEX");
                for (String patchClass : classPatches.stringPropertyNames().stream()
                        .map(classPatches::getProperty).map(String::trim).toList()) {
                    String dexName = "L" + patchClass.replace('.', '/') + ";";
                    require(dex.contains(dexName), "Declared class patch missing from DEX: " + dexName);
                }
            }
        }
        if (!android) {
            ClassLoader host = ExtensionPackCheck.class.getClassLoader();
            try (var clientLoader = new URLClassLoader(new URL[]{client.toUri().toURL()}, host)) {
                for (String name : List.of(
                        "io.github.rwpp.api.ApiRuntime",
                        "io.github.rwpp.api.event.hooks.UnitOverlayClassPatch",
                        "io.github.rwpp.api.ui.aero.AeroSciFiTheme",
                        "org.koin.core.Koin",
                        "org.slf4j.LoggerFactory"
                )) {
                    Class.forName(name, false, clientLoader);
                }
                Object framework = Class.forName(descriptor.uiFramework(), true, clientLoader).getConstructor().newInstance();
                require(framework instanceof UiFramework, "UI framework cannot be instantiated");
                Class.forName("io.github.rwpp.api.game.audio.SoundDecoding_jvmKt", false, clientLoader)
                        .getMethod("decodePlatformSound", byte[].class, String.class);

                Class<?> decoderType = Class.forName("org.newdawn.slick.openal.OggDecoder", true, host);
                Object decoder = decoderType.getConstructor().newInstance();
                var getData = decoderType.getMethod("getData", java.io.InputStream.class);
                try (var clientArchive = new ZipFile(client.toFile())) {
                    var sounds = clientArchive.stream().filter(e -> e.getName().endsWith(".ogg")).toList();
                    require(!sounds.isEmpty(), "Client UI sound assets missing");
                    for (var entry : sounds) {
                        try (var sound = clientArchive.getInputStream(entry)) {
                            Object decoded = getData.invoke(decoder, new java.io.BufferedInputStream(sound));
                            Class<?> data = decoded.getClass();
                            int channels = data.getField("channels").getInt(decoded);
                            int rate = data.getField("rate").getInt(decoded);
                            ByteBuffer samples = (ByteBuffer) data.getField("data").get(decoded);
                            require((channels == 1 || channels == 2) && rate > 0 && samples.remaining() > 0,
                                    "Desktop sound did not decode: " + entry.getName());
                        }
                    }
                }

                var loggerFactory = Class.forName("org.slf4j.LoggerFactory", true, clientLoader);
                Object logger = loggerFactory.getMethod("getILoggerFactory").invoke(null);
                require(logger.getClass().getName().equals("org.slf4j.simple.SimpleLoggerFactory"),
                        "Unified client cannot discover SLF4J SimpleLoggerFactory: " + logger.getClass().getName());
                Object mainDispatcher = Class.forName("kotlinx.coroutines.Dispatchers", true, clientLoader)
                        .getMethod("getMain").invoke(null);
                require(mainDispatcher.getClass().getName().startsWith("kotlinx.coroutines.swing."),
                        "Unified client cannot discover Dispatchers.Main: " + mainDispatcher);

                // Smoke-check unified extension class loading (onLoad initializes Koin + GameMainDispatcher + TransportRuntime).
                var extClass = Class.forName(descriptor.mainClass(), true, clientLoader);
                require(Extension.class.isAssignableFrom(extClass), "Main class is not an RWML Extension");
                var instance = (Extension) extClass.getConstructor().newInstance();
                require(instance != null, "Could not instantiate RwppExtension");
            }
        }
    }

    private static void verifySplitJoin(String platform, Path baseArchive, Path partsListFile, Path outputDir) throws Exception {
        boolean android = platform.equals("android");
        Path workDir = outputDir != null ? outputDir : Files.createTempDirectory("rwpp-split-check-");
        Files.createDirectories(workDir);
        List<Path> parts = Files.readAllLines(partsListFile, StandardCharsets.UTF_8).stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Path::of)
                .toList();
        require(!parts.isEmpty(), "Expected at least one split part for " + platform);
        try (ZipFile base = new ZipFile(baseArchive.toFile())) {
            require(base.getEntry("META-INF/extension.properties") != null, "Thin base archive missing descriptor");
            require(base.getEntry("io/github/rwpp/RwppExtension.class") == null,
                    "Thin base archive must be fail-closed and omit mainClass RwppExtension.class");
            require(base.stream().noneMatch(e -> !e.isDirectory() && e.getName().matches("classes\\d*\\.dex")),
                    "Thin base archive must be fail-closed and omit classes*.dex");
        }
        Path joined = workDir.resolve("joined-" + platform + ".jar");
        Files.deleteIfExists(joined);
        // Exercise RWML 1.0.5's real SplitExtensionArchive.join (fails on any duplicate entry or broken DEX renumbering).
        List<Path> sources = new ArrayList<>();
        sources.add(baseArchive);
        sources.addAll(parts);
        var joinMethod = Class.forName("io.github.rwml.core.repository.SplitExtensionArchive")
                .getDeclaredMethod("join", List.class, Path.class, boolean.class);
        joinMethod.setAccessible(true);
        try {
            joinMethod.invoke(null, sources, joined, android);
        } catch (java.lang.reflect.InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
        var descriptor = ExtensionDescriptorReader.read(joined);
        verifyUnifiedArchive(joined, android, descriptor);
        System.out.println("SPLIT_JOIN_OK platform=" + platform + " parts=" + parts.size() + " joinedBytes=" + Files.size(joined));
    }

    private static void verifyOfficialExtensions(String platform, Path clientJar, List<Path> optionalJars) throws Exception {
        boolean android = platform.equals("android");
        var clientDescriptor = ExtensionDescriptorReader.read(clientJar);
        require("io.github.rwpp".equals(clientDescriptor.id()), "Expected unified client id io.github.rwpp, got " + clientDescriptor.id());

        List<ExtensionDescriptor> allDescriptors = new ArrayList<>();
        allDescriptors.add(clientDescriptor);
        for (Path jar : optionalJars) {
            var descriptor = ExtensionDescriptorReader.read(jar);
            require(descriptor.dependencyIds().contains("io.github.rwpp"),
                    descriptor.id() + " must declare hard dependency on io.github.rwpp: " + descriptor.dependsOn());
            require(descriptor.accepts("io.github.rwpp", clientDescriptor.version()),
                    descriptor.id() + " dependency " + descriptor.dependsOn() + " is not satisfied by io.github.rwpp " + clientDescriptor.version());
            require(!descriptor.minRwmlVersion().isBlank(),
                    descriptor.id() + " must declare minRwmlVersion");
            allDescriptors.add(descriptor);
        }

        var resolution = new ExtensionDependencyResolver().resolve(allDescriptors);
        require(resolution.excluded().isEmpty(), "Official extension dependency resolution excluded: " + resolution.excluded());
        var order = resolution.loadOrder();
        require(order.size() == allDescriptors.size(), "Expected " + allDescriptors.size() + " loaded extensions, got " + order.size());
        require("io.github.rwpp".equals(order.get(0).id()), "io.github.rwpp must load first, got " + order.get(0).id());

        if (android) {
            for (Path jar : optionalJars) {
                var descriptor = ExtensionDescriptorReader.read(jar);
                try (ZipFile zip = new ZipFile(jar.toFile())) {
                    require(zip.getEntry("classes.dex") != null, "Missing classes.dex in " + jar.getFileName());
                    Set<String> dex = dexClasses(zip);
                    String mainDexName = "L" + descriptor.mainClass().replace('.', '/') + ";";
                    require(dex.contains(mainDexName), "Missing mainClass " + mainDexName + " in DEX of " + jar.getFileName());
                }
            }
        } else {
            ClassLoader host = ExtensionPackCheck.class.getClassLoader();
            try (var clientLoader = new URLClassLoader(new URL[]{clientJar.toUri().toURL()}, host)) {
                for (Path jar : optionalJars) {
                    var descriptor = ExtensionDescriptorReader.read(jar);
                    try (var extLoader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, clientLoader)) {
                        var extClass = Class.forName(descriptor.mainClass(), false, extLoader);
                        require(Extension.class.isAssignableFrom(extClass),
                                descriptor.mainClass() + " in " + descriptor.id() + " is not an RWML Extension");
                    }
                }
            }
        }
        System.out.println("OFFICIAL_EXTENSIONS_OK platform=" + platform + " count=" + allDescriptors.size()
                + " client=" + clientDescriptor.version()
                + " order=" + order.stream().map(ExtensionDescriptor::id).toList());
    }

    private static Set<String> dexClasses(ZipFile archive) throws Exception {
        Set<String> result = new HashSet<>();
        for (var entry : archive.stream().filter(e -> e.getName().matches("classes[0-9]*\\.dex")).toList()) {
            byte[] bytes;
            try (var stream = archive.getInputStream(entry)) {
                bytes = stream.readAllBytes();
            }
            ByteBuffer dex = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            require(dex.getInt(0) == 0x0a786564, "Invalid DEX header");
            int strings = dex.getInt(60), types = dex.getInt(68);
            int size = dex.getInt(96), definitions = dex.getInt(100);
            for (int i = 0; i < size; i++) {
                int type = dex.getInt(definitions + i * 32);
                int string = dex.getInt(types + type * 4);
                int offset = dex.getInt(strings + string * 4);
                while ((bytes[offset++] & 0x80) != 0) { /* Skip UTF-16 length (ULEB128). */ }
                int end = offset;
                while (bytes[end] != 0) end++;
                result.add(new String(bytes, offset, end - offset, StandardCharsets.UTF_8));
            }
        }
        return result;
    }
}
