import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipFile;

/** Build-time only. Ship only the required native libraries, reader, workers and languages. */
class PrepareScanner {
    static final Path CACHE = Path.of(".tools/scan-cache");
    static final String MAVEN = "https://repo.maven.apache.org/maven2/net/sourceforge/";
    static final String NPM = "https://registry.npmjs.org/";
    static final String DATA = "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/";
    static boolean offline;

    public static void main(String[] args) throws Exception {
        String target = args.length == 0 ? "both" : args[0];
        offline = args.length > 1 && args[1].equals("offline");
        if (!target.matches("desktop|web|both")) throw new IllegalArgumentException("desktop | web | both");
        Files.createDirectories(CACHE);
        if (!target.equals("web")) desktop(Path.of(".tools/scanner"));
        if (!target.equals("desktop")) web(Path.of("web_client/web/scan-assets"));
    }

    static Path fetch(String name, String url, String digest) throws Exception {
        var file = CACHE.resolve(name);
        byte[] bytes;
        if (Files.exists(file)) bytes = Files.readAllBytes(file);
        else {
            if (offline) throw new IOException("Offline, missing " + file);
            var connection = URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(45000);
            try (var input = connection.getInputStream()) { bytes = input.readAllBytes(); }
        }
        String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!digest.equals(actual)) throw new IOException("Unexpected SHA-256 for " + file);
        if (!Files.exists(file)) Files.write(file, bytes);
        return file;
    }
    static void put(Path file, byte[] bytes) throws IOException {
        if (Files.isRegularFile(file) && java.util.Arrays.equals(bytes,Files.readAllBytes(file))) return;
        Files.write(file, bytes);
    }
    static void data(Path out) throws Exception {
        Files.createDirectories(out);
        for (var lang : new String[]{"eng","vie"}) {
            String file = lang + ".traineddata";
            var path = fetch(file, DATA+file, lang.equals("eng")
                    ? "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"
                    : "79df64caf7bcfb2a27df5042ecb6121e196eada34da774956995747636d5bfa1");
            put(out.resolve(file), Files.readAllBytes(path));
        }
        var license = fetch("Apache-2.0.txt","https://www.apache.org/licenses/LICENSE-2.0.txt",
                "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30");
        put(out.resolve("Apache-2.0.txt"),Files.readAllBytes(license));
        put(out.resolve("NOTICE.txt"), ("Tesseract OCR, tessdata_fast and ZXing (Apache 2.0)\n" +
                "https://github.com/tesseract-ocr/tessdata_fast\nhttps://github.com/tesseract-ocr/tesseract\n" +
                "https://github.com/zxing/zxing\nhttps://github.com/zxing-cpp/zxing-cpp\n").getBytes());
    }
    static void dll(Path from, Path out, String name) throws IOException {
        try (var zip = new ZipFile(from.toFile());
             var stream = zip.getInputStream(zip.getEntry("win32-x86-64/"+name))) {
            put(out.resolve(name),stream.readAllBytes());
        }
    }
    static void desktop(Path out) throws Exception {
        data(out);
        dll(fetch("tess4j-5.16.0.jar",MAVEN+"tess4j/tess4j/5.16.0/tess4j-5.16.0.jar",
                "5d3a56a0e550b64f1d3f25d850588619fa618657fbd10ce83b2fdb836726cad3"),out,"libtesseract551.dll");
        dll(fetch("lept4j-1.21.1.jar",MAVEN+"lept4j/lept4j/1.21.1/lept4j-1.21.1.jar",
                "af78d54322d797ce11ebad1901de682957ee9d64269e5d0196866a61aeff680e"),out,"libleptonica1850.dll");
        put(out.resolve("Leptonica.txt"), Files.readAllBytes(fetch("Leptonica.txt",
                "https://raw.githubusercontent.com/DanBloomberg/leptonica/master/leptonica-license.txt",
                "87829abb5bbb00b55a107365da89e9a33f86c4250169e5a1e5588505be7d5806")));
    }
    static void unpack(Path archive, String item, Path target) throws Exception {
        var process = new ProcessBuilder("tar","-xOf",archive.toString(),"package/"+item)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        byte[] bytes;
        try (var in = process.getInputStream()) { bytes=in.readAllBytes(); }
        if (process.waitFor()!=0 || bytes.length==0) throw new IOException("Cannot extract "+item);
        put(target, bytes);
    }
    static void web(Path out) throws Exception {
        data(out);
        var qr = fetch("zxing.tgz",NPM+"zxing-wasm/-/zxing-wasm-3.1.9.tgz",
                "4f273385f024311f47ea4a183a13fc1fef21fac6fdca975c783353e6514fcb3c");
        unpack(qr,"dist/iife/reader/index.js",out.resolve("reader.js"));
        unpack(qr,"dist/reader/zxing_reader.wasm",out.resolve("zxing_reader.wasm"));
        unpack(qr,"LICENSE",out.resolve("ZXing-WASM-LICENSE.txt"));
        var core = fetch("core.tgz",NPM+"tesseract.js-core/-/tesseract.js-core-7.0.0.tgz",
                "ba584355515eaff877552022853c0e71f2cb70466e759d1d6940484929718ee0");
        String file="tesseract-core-lstm.wasm.js";
        unpack(core,file,out.resolve(file));
        unpack(core,"LICENSE",out.resolve("Tesseract.js-core-LICENSE.txt"));
    }
}
