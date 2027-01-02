package com.libertyrecomp;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.net.ssl.HttpsURLConnection;

/** Pinned publisher package validation for explicit download. */
final class VerifiedTurnipZ {
    private VerifiedTurnipZ() {}
    static final String URL_TEXT="https://github.com/AlexSanz0902/turnip-sd865-z/releases/download/v0.5.0/TurnipZ-0.5.0.zip";
    static final String DIRECTORY="TurnipZ-v0.5.0-verified";
    private static final int ZIP_LENGTH=2_986_440;
    private static final String ZIP_SHA="fc60f2012aae6dfafcb6f122641f86e24224d347b37ec00962b81729a8cbeed7";
    private static final String ELF="libvulkan_freedreno.so",META="meta.json";
    private static final String ELF_SHA=DriverFingerprint.TURNIP_Z_050;
    private static final String META_SHA="ae4671056e6a57a222db4274088bcdfb4a6648b735c7746d8310b4109947d2bc";
    static final long ELF_LENGTH=14_712_552,META_LENGTH=257;
    private static final long NETWORK_LIMIT_NS=60_000_000_000L;

    static boolean deviceSupported(int api,long pageBytes,boolean arm64,String board,String soc,String hardware,String kgsl) {
        if(api<30 || pageBytes!=4096 || !arm64) return false;
        String gpu=normalize(kgsl);
        // A revision is often attached to the model, e.g. Adreno740v3.
        java.util.regex.Matcher id=java.util.regex.Pattern.compile(
                "^adreno\\s*(?:\\(tm\\)\\s*)?(\\d{3,4})(?:v\\d+)?(?:\\b.*)?$").matcher(gpu);
        if(id.matches())return id.group(1).equals("650") || id.group(1).equals("740");
        if(gpu.matches(".*(?:mali|powervr|xclipse|tegra).*"))return false;
        String chip=normalize(soc);
        if(chip.matches("(?:qualcomm\\s+)?sm(?:8250|8550)(?:[-_][a-z0-9]+)?(?:\\s+.*)?")
                || chip.matches("(?:qualcomm\\s+)?snapdragon(?:\\s+\\(tm\\))?\\s+8\\s+gen\\s+2(?:\\s+.*)?")) return true;
        if(chip.matches(".*\\b(?:sm|sdm|mt)\\d{4}.*"))return false;
        return normalize(hardware).equals("kalama") || normalize(board).equals("kalama");
    }
    // Streaming SAF providers often cannot reopen or seek. Probe at most one
    // candidate plus one byte and rewind non-matches for the normal ZIP path.
    static boolean importIfPinned(Path root,java.io.BufferedInputStream source,int api,long pageBytes)
            throws IOException {
        source.mark(ZIP_LENGTH+2);
        int used=0;
        byte[] bytes=new byte[ZIP_LENGTH+1];
        while(used<bytes.length) {
            int n=source.read(bytes,used,bytes.length-used);
            if(n<0) break;
            if(n==0) throw new IOException("Incomplete driver ZIP.");
            used+=n;
        }
        if(used!=ZIP_LENGTH || !ZIP_SHA.equals(hex(sha256().digest(java.util.Arrays.copyOf(bytes,used))))) {
            source.reset();
            return false;
        }
        if(api<30 || pageBytes!=4096)
            throw new IOException("TurnipZ 0.5.0 requires Android 11 or newer with 4 KiB pages.");
        // Import is independent of vendor GPU strings. Selection and launch
        // still validate device compatibility. Re-import returns the same slot.
        install(root,java.util.Arrays.copyOf(bytes,used));
        return true;
    }
    private static String normalize(String s){return s==null?"":s.trim().toLowerCase(Locale.ROOT);}
    static boolean endpoint(URL url) {
        return "https".equalsIgnoreCase(url.getProtocol())&&(url.getPort()==-1||url.getPort()==443)
                &&url.getUserInfo()==null&&url.getRef()==null
                &&java.util.Arrays.asList("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com")
                        .contains(normalize(url.getHost()));
    }

    static Path downloadAndInstall(Path root)throws IOException {
        // A repeat tap can finish offline, but only after checking both pinned files.
        synchronized(VerifiedTurnipZ.class) {
            Path installed=existing(root);
            if(installed!=null)return installed;
        }
        // No authentication or account credentials are needed for this public asset.
        return install(root,download());
    }
    private static byte[] download()throws IOException {
        URL next=new URL(URL_TEXT);
        long start=System.nanoTime();
        for(int redirects=0;redirects<=4;redirects++){
            if(!endpoint(next)||System.nanoTime()-start>NETWORK_LIMIT_NS)throw new IOException("Unexpected publisher redirect");
            HttpsURLConnection c=(HttpsURLConnection)next.openConnection();
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setConnectTimeout(10_000);c.setReadTimeout(15_000);
            c.setRequestProperty("Accept-Encoding","identity");
            try{
                int status=c.getResponseCode();
                if(status==301||status==302||status==303||status==307||status==308){
                    String raw=c.getHeaderField("Location");
                    if(raw==null)throw new IOException("Missing publisher redirect");
                    next=new URL(next,raw);
                    continue;
                }
                if(status!=200)throw new IOException("Publisher returned HTTP "+status);
                long length=c.getContentLengthLong();
                if(length!=-1&&length!=ZIP_LENGTH)throw new IOException("Release size changed");
                try(InputStream in=c.getInputStream()){
                    byte[] bytes=new byte[ZIP_LENGTH];
                    int used=0;
                    while(used<bytes.length){
                        if(System.nanoTime()-start>NETWORK_LIMIT_NS)throw new IOException("Download timed out");
                        int n=in.read(bytes,used,bytes.length-used);
                        if(n<0)break;
                        if(n==0)throw new IOException("Incomplete download");
                        used+=n;
                    }
                    if(used!=ZIP_LENGTH||in.read()!=-1)throw new IOException("Release size changed");
                    return bytes;
                }
            }finally{c.disconnect();}
        }
        throw new IOException("Too many publisher redirects");
    }

    static synchronized Path install(Path root,byte[] archive)throws IOException{
        return install(root,archive,()->false);
    }

    static synchronized boolean alreadyInstalled(Path root) throws IOException {
        return existing(root)!=null;
    }

    private static Path install(Path root,byte[] archive,BooleanSupplier stopped)throws IOException{
        active(stopped);
        if(archive.length!=ZIP_LENGTH||!hex(sha256().digest(archive)).equals(ZIP_SHA))
            throw new IOException("ZIP checksum did not match the pinned publisher release");
        Path target=existing(root);
        if(target!=null)return target;
        Path stage=stage(root);
        try{
            Set<String> seen=new HashSet<>();
            try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(archive))){
                for(ZipEntry e;(e=zip.getNextEntry())!=null;){
                    String name=e.getName();
                    if(e.isDirectory()||!(ELF.equals(name)||META.equals(name))||!seen.add(name))
                        throw new IOException("Unexpected ZIP member");
                    long length=name.equals(ELF)?ELF_LENGTH:META_LENGTH;
                    Path output=stage.resolve(name);
                    try(OutputStream f=Files.newOutputStream(output,StandardOpenOption.CREATE_NEW)){
                        copyAndCheck(zip,f,length,name.equals(ELF)?ELF_SHA:META_SHA,stopped);
                    }
                    zip.closeEntry();
                }
            }
            if(seen.size()!=2)throw new IOException("Incomplete release archive");
            DriverElf.check(stage.resolve(ELF).toFile(),4096);
            active(stopped);
            return Files.move(stage,root.resolve(DIRECTORY));
        }finally{clean(stage);}
    }

    private static Path existing(Path root)throws IOException {
        if(Files.exists(root,LinkOption.NOFOLLOW_LINKS)&&!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The driver directory is not a regular directory");
        Path target=root.resolve(DIRECTORY);
        if(!Files.exists(target,LinkOption.NOFOLLOW_LINKS))return null;
        if(verifyDirectory(target))return target;
        throw new IOException("A different driver already uses the verified import slot; nothing was overwritten");
    }
    static boolean verifyDirectory(Path target)throws IOException {
        if(!Files.isDirectory(target,LinkOption.NOFOLLOW_LINKS)
                ||!matches(target.resolve(ELF),ELF_LENGTH,ELF_SHA)
                ||!matches(target.resolve(META),META_LENGTH,META_SHA))return false;
        try(java.util.stream.Stream<Path> members=Files.list(target)){
            return members.limit(3).count()==2;
        }
    }
    private static Path stage(Path root)throws IOException {
        Files.createDirectories(root);
        if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The driver directory is not a regular directory");
        return Files.createTempDirectory(root,".turnipz-");
    }
    private static void clean(Path stage)throws IOException {
        // Clean only the two allowed files in our own uncommitted staging directory.
        Files.deleteIfExists(stage.resolve(ELF));Files.deleteIfExists(stage.resolve(META));Files.deleteIfExists(stage);
    }
    private static void active(BooleanSupplier stopped)throws IOException{
        if(Thread.currentThread().isInterrupted()||stopped.getAsBoolean())throw new IOException("Cancelled");
    }
    private static boolean matches(Path file,long length,String hash)throws IOException{
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)!=length)return false;
        try(InputStream in=Files.newInputStream(file)){
            copyAndCheck(in,null,length,hash,()->false);return true;
        }catch(IOException e){return false;}
    }
    private static void copyAndCheck(InputStream in,OutputStream out,long length,String expected,
            BooleanSupplier stopped)throws IOException{
        MessageDigest digest=sha256();long total=0;byte[] buffer=new byte[32768];
        for(int n;(n=in.read(buffer))!=-1;){
            active(stopped);
            total+=n;
            if(n==0||total>length)throw new IOException("Release member size changed");
            digest.update(buffer,0,n);if(out!=null)out.write(buffer,0,n);
        }
        if(total!=length||!hex(digest.digest()).equals(expected))throw new IOException("Release member checksum changed");
    }
    private static MessageDigest sha256()throws IOException{
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new IOException("SHA-256 unavailable",e);}
    }
    private static String hex(byte[] bytes){
        final String digits="0123456789abcdef";StringBuilder out=new StringBuilder(bytes.length*2);
        for(byte b:bytes)out.append(digits.charAt((b>>>4)&15)).append(digits.charAt(b&15));
        return out.toString();
    }
}
