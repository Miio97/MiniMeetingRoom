package client.scan;

import com.google.zxing.*;
import com.google.zxing.client.result.*;
import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

/** Coordinates refer to the frozen, unscaled video frame, including the crop offset. */
public record ScanResult(String text, List<Region> words, List<Hit> hits) {
    public record Region(int x, int y, int width, int height, int start, int end) {}
    public record Hit(String kind, String value, Region box) {
        @Override public String toString() {
            if (kind.equals("Wi-Fi")) return kind + " · Chọn để xem";
            String preview = value.replaceAll("\\s+", " ");
            return kind + " · " + (preview.length() > 52 ? preview.substring(0,52)+"…" : preview);
        }
    }
    static final Pattern LINK = Pattern.compile("(?i)(?:https?://|www\\.)[^\\s<>\"']+");
    private static final Pattern TOKEN = Pattern.compile(
            "(?iu)(?<web>"+LINK.pattern()+")|(?<mail>[\\w.+-]+@[\\w.-]+\\.[a-z]{2,})"
            +"|(?<ip>\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b)"
            +"|(?<phone>(?<!\\w)\\+?\\d(?:[ .()-]*\\d){8,14}(?!\\w))"
            +"|(?:mã (?:lớp|phòng|tham gia)|class code|join code)\\s*[:#-]?\\s*(?<code>[\\w-]{4,40})");
    private static final Pattern SOURCE = Pattern.compile(
            "(?m)^\\s*(?:#include|import |(?:public |private |static |void |int |def |const |function |class |let |var )\\w+)|[;{}]\\s*$");

    public static URI webAddress(String raw) {
        String s = raw.strip();
        if (!LINK.matcher(s).matches()) return null;
        try {
            URI uri = URI.create(s.regionMatches(true,0,"www.",0,4) ? "https://"+s : s);
            return uri.getHost()!=null && uri.getRawUserInfo()==null ? uri : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    static Hit qr(Result result, Region region) {
        String raw = result.getText();
        ParsedResult parsed = ResultParser.parseResult(result);
        if (parsed instanceof WifiParsedResult wifi)
            return new Hit("Wi-Fi", "SSID: "+wifi.getSsid()+"\nBảo mật: "+wifi.getNetworkEncryption()
                    +"\nMật khẩu: "+Objects.toString(wifi.getPassword(),""), region);
        if (parsed instanceof AddressBookParsedResult person)
            return new Hit("Liên hệ",person.getDisplayResult(),region);
        if (parsed instanceof EmailAddressParsedResult mail && mail.getTos()!=null)
            return new Hit("Email",String.join(", ",mail.getTos()),region);
        if (parsed instanceof TelParsedResult tel) return new Hit("Điện thoại",tel.getNumber(),region);
        if (raw.matches("\\+?[\\d ()-]{9,20}")) return new Hit("Điện thoại",raw,region);
        return new Hit(webAddress(raw)!=null ? "Website" : "QR",raw,region);
    }

    static ScanResult tsv(String tsv, int left, int top) {
        List<Region> words = new ArrayList<>();
        List<Hit> hits = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        String line = "";
        int origin = Integer.MAX_VALUE, last = 0;
        for (String row : tsv.split("\n")) {
            if (!row.startsWith("5\t")) continue;
            String[] f = row.split("\t",12);
            if (f.length != 12 || f[11].isBlank()) continue;
            String key = f[2]+"/"+f[3]+"/"+f[4], word=f[11].strip();
            int x=Integer.parseInt(f[6]), y=Integer.parseInt(f[7]);
            int w=Integer.parseInt(f[8]), h=Integer.parseInt(f[9]);
            int unit=Math.max(1,w/Math.max(1,word.length()));
            if (!line.equals(key)) {
                origin=Math.min(origin,x);
                if (!text.isEmpty()) text.append('\n');
                text.append(" ".repeat(Math.min(40,(x-origin)/unit)));
                line=key;
            } else text.append(" ".repeat(Math.clamp((x-last)/unit,1,24)));
            int start=text.length();
            text.append(word);
            words.add(new Region(x+left,y+top,w,h,start,text.length()));
            last=x+w;
        }
        var matcher=TOKEN.matcher(text);
        while (matcher.find() && hits.size()<256) {
            String group=matcher.group("web")!=null?"web":matcher.group("mail")!=null?"mail":
                    matcher.group("ip")!=null?"ip":matcher.group("phone")!=null?"phone":"code";
            String kind=switch(group) {
                case "web" -> "Website";
                case "mail" -> "Email";
                case "phone" -> "Điện thoại";
                case "ip" -> "IP";
                default -> "Mã tham gia";
            };
            String value=matcher.group(group).replaceFirst("[.,;!]+$","");
            int start=matcher.start(group);
            var pos=words.stream().filter(r->r.end()>start).findFirst().orElseThrow();
            hits.add(new Hit(kind,value,new Region(pos.x,pos.y,pos.width,pos.height,start,start+value.length())));
        }
        var code=SOURCE.matcher(text);
        if (code.find()) {
            int start=text.lastIndexOf("\n",code.start()-1)+1;
            hits.add(new Hit("Mã lập trình",text.substring(start),new Region(0,0,0,0,start,text.length())));
        }
        return new ScanResult(text.toString(),words,hits);
    }
}
