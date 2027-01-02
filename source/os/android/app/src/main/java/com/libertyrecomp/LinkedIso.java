package com.libertyrecomp;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import static com.libertyrecomp.BuildReceipt.*;

/** Optional read-only link to the single ISO chosen with Open Document.
 * The installation contains a grant identifier, never a document path or URI. */
final class LinkedIso implements AutoCloseable {
    private static final String LOST="Reconnect the ISO or select it and Title Update 8 again in Game files.";
    private static final int READ=Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private final ContentResolver resolver;
    private final SharedPreferences links;
    private final String slot;
    private boolean acquired,committed;
    private String id="";

    LinkedIso(Context c,File root){
        resolver=c.getContentResolver();
        links=c.getSharedPreferences("iso-links",Context.MODE_PRIVATE);
        slot=textHash(root.getAbsolutePath());
    }
    private static Uri find(ContentResolver resolver,String id) {
        for(UriPermission p:resolver.getPersistedUriPermissions()){
            Uri u=p.getUri();
            if(p.isReadPermission() && "content".equals(u.getScheme()) && textHash(u.toString()).equals(id))return u;
        }
        return null;
    }
    String retain(String source)throws IOException {
        if(source==null||!source.startsWith("content://"))throw new IOException("Choose Copy files for this disc.");
        Uri uri=Uri.parse(source);
        id=textHash(source);
        try{
            if(find(resolver,id)==null){
                resolver.takePersistableUriPermission(uri,READ);
                acquired=true;
            }
            if(uri.equals(find(resolver,id)))return id;
        }catch(RuntimeException unavailable){/* The provider may offer a temporary grant only. */}
        throw new IOException("This provider cannot keep the ISO available. Choose Copy files.");
    }
    // Track volumes independently. Replacing one installation must never revoke
    // access used by a different volume, including a temporarily detached card.
    void published(){
        committed=true;
        String previous=links.getString(slot,"");
        SharedPreferences.Editor edit=links.edit();
        if(id.isEmpty())edit.remove(slot);else edit.putString(slot,id);
        if(edit.commit()&&!previous.equals(id))releaseUnused(previous);
    }
    private void releaseUnused(String candidate){
        if(candidate.isEmpty())return;
        try{
            for(Map.Entry<String,?> e:links.getAll().entrySet())if(candidate.equals(e.getValue()))return;
            Uri uri=find(resolver,candidate);
            if(uri!=null)resolver.releasePersistableUriPermission(uri,READ);
        }catch(RuntimeException ignored){/* Already disconnected or revoked. */}
    }
    @Override public void close(){if(acquired&&!committed)releaseUnused(id);}

    static String identifier(Path game)throws IOException {
        Path manifest=game.resolve(".install-manifest");
        if(!regular(manifest))return "";
        return IsoRecord.identifier(read(manifest,16384));
    }
    static ParcelFileDescriptor open(Context c,Path game)throws IOException {
        String id=identifier(game);
        if(id.isEmpty())return null;
        ContentResolver resolver=c.getContentResolver();
        try{
            Uri uri=find(resolver,id);
            if(uri!=null){
                ParcelFileDescriptor fd=resolver.openFileDescriptor(uri,"r");
                if(fd!=null)return fd;
            }
        }catch(IOException | RuntimeException unavailable){/* Do not log a personal document URI. */}
        throw new IOException(LOST);
    }
    static void checkAvailable(Context c,Path game)throws IOException {
        try(ParcelFileDescriptor fd=open(c,game)){
            if(fd!=null && (!Installer.nativeCanMap(fd.getFd())||
                    !Installer.inspect("",fd.getFd()).supported))throw new IOException(LOST);
        }
    }
}
