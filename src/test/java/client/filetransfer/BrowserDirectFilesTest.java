package client.filetransfer;
import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import common.filetransfer.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.net.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="mmr.files.browser",matches="true")
class BrowserDirectFilesTest {
 @TempDir Path dir;
 @Test void transfersBothDirectionsWithDiskResume() throws Exception {
  boolean relay = Boolean.getBoolean("mmr.files.turn");
  String ice = relay ? Objects.requireNonNull(System.getenv("MMR_TEST_FILE_ICE")) : "[]";
  byte[] data=new byte[1500123];new Random(4).nextBytes(data);
  Path source=dir.resolve("source"),target=dir.resolve("target");Files.write(source,data);
  String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
  var metadata=new FileMetadata(1,1,1,"native","source","application/octet-stream",data.length,hash,"2026-12-09T00:00:00Z");
  var json=new Gson();var events=new LinkedBlockingQueue<JsonObject>();
  var result=new CompletableFuture<JsonObject>();var downloaded=new CompletableFuture<Boolean>();
  var workers=Executors.newVirtualThreadPerTaskExecutor();
  try(var rtc=new RtcFileClient((type,b)->{
   if(type.equals("ICE_CONFIG")){
    var config = new JsonObject(); config.add("iceServers", JsonParser.parseString(ice)); return config;
   }
   if(relay && type.equals("P2P_RTC_OFFER") && !b.has("relay"))return new JsonObject();
   if(type.equals("P2P_RTC_SHARE")){var r=new JsonObject();r.add("file",json.toJsonTree(metadata));return r;}
   var e=b.deepCopy();e.addProperty("type",type);e.addProperty("participantId","native");
   e.addProperty("shareId","browser-share");events.add(e);return new JsonObject();
  })){
   var upload=new FileTransferClient.Upload(UUID.randomUUID(),1,source,"source","application/octet-stream",data.length,Files.getLastModifiedTime(source).toMillis(),hash);
   rtc.share(upload,new FileTransferClient.Cancellation());
   var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(workers);
   server.createContext("/",x->{
    try{
     String p=x.getRequestURI().getPath(),s;
     switch(p){
      case "/signal"->{var b=JsonParser.parseString(new String(x.getRequestBody().readAllBytes())).getAsJsonObject();
       String type=b.remove("type").getAsString();b.addProperty("participantId","browser");b.addProperty("shareId",upload.transferId().toString());
       if (!relay || b.has("relay")) rtc.event(type,b);
       s="{}";}
      case "/ice"->s=ice;
      case "/events"->{var a=new JsonArray();JsonObject e;while((e=events.poll())!=null)a.add(e);s=a.toString();}
      case "/hash"->s="\""+hash+"\"";
      case "/download"->{workers.submit(()->{
       try(var out=FileChannel.open(target,StandardOpenOption.CREATE,StandardOpenOption.WRITE,StandardOpenOption.READ)){
        out.write(java.nio.ByteBuffer.wrap(Arrays.copyOf(data,16384)));
        rtc.receive(metadata,out,16384,new FileTransferClient.Cancellation(),new FileTransferClient.Reporter(null,"test",data.length,16384));
        downloaded.complete(true);
       }catch(Throwable e){downloaded.completeExceptionally(e);}
      });s="{}";}
      case "/received"->{s=String.valueOf(downloaded.isDone());}
      case "/done"->{result.complete(JsonParser.parseString(new String(x.getRequestBody().readAllBytes())).getAsJsonObject());s="{}";}
      default->{s=Files.readString(p.endsWith(".js")?Path.of("web_client/web"+p):Path.of("web_client/test/browser/direct_files_check.html"));
       x.getResponseHeaders().set("Content-Type",p.endsWith(".js")?"text/javascript":"text/html");}
     }
     byte[] bytes=s.getBytes(java.nio.charset.StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);
    }catch(Exception e){x.sendResponseHeaders(500,-1);}finally{x.close();}
   });server.start();
   var process=new ProcessBuilder("C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe","--headless=new","--no-first-run",
    "--disable-crashpad-for-testing","--disable-breakpad","--disable-background-networking",
    "--disable-background-mode","--disable-background-timer-throttling","--user-data-dir="+dir.resolve("edge"),"http://127.0.0.1:"+server.getAddress().getPort())
    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
   try{
    var r=result.get(75,TimeUnit.SECONDS);assertTrue(r.get("passed").getAsBoolean(),r.toString());
    assertTrue(downloaded.get(15,TimeUnit.SECONDS));assertArrayEquals(data,Files.readAllBytes(target));
   }finally{var children=process.descendants().toList();
    process.destroyForcibly();children.forEach(ProcessHandle::destroyForcibly);
    process.waitFor(5,TimeUnit.SECONDS);
    for(var child:children)if(child.isAlive())child.onExit().get(5,TimeUnit.SECONDS);
    Thread.sleep(3000);server.stop(0);}
  }finally{workers.shutdownNow();}
 }
}
