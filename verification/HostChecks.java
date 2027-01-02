package com.libertyrecomp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static com.libertyrecomp.BuildReceipt.*;

/** Host-side regression checks. Test data consists only of temporary files. */
public final class HostChecks {
    private interface Work { void run()throws Exception; }
    private static void expectFailure(String name,Work work)throws Exception{
        try{work.run();}
        catch(IOException expected){return;}
        throw new AssertionError("Accepted "+name);
    }
    private static void verifyFrames(Path temp)throws Exception{
        FrameOptions profile=FrameOptions.read(temp);
        int[] defaults={2,0,0,2,1,1,1};
        for(FrameOptions.Option option:FrameOptions.Option.values())
            check(profile.get(option)==defaults[option.ordinal()],"Unexpected default "+option.label);
        check(profile.rate()==30&&profile.output(true)==60&&profile.output(false)==30,"Frame targets");
        check(profile.lead()==1&&profile.flow()==100&&profile.wantsFrames(),"Frame profile");
        for(FrameOptions.Option option:FrameOptions.Option.values()){
            for(int i=0;i<option.choices.length;i++){
                FrameOptions changed=profile.with(option,i);
                check(changed.save(temp)&&FrameOptions.read(temp).get(option)==i,"Frame option persistence");
            }
        }
        check(profile.save(temp),"Restoring defaults");
        check(!profile.with(FrameOptions.Option.RATE,0).adjustable(FrameOptions.Option.QUALITY),"Native mode");
        check(!profile.with(FrameOptions.Option.PACE,1).adjustable(FrameOptions.Option.LEAD),"Pacing control");
    }
    private static void verifyGraphics()throws Exception{
        for(GraphicsLaunchPolicy.Preset preset:GraphicsLaunchPolicy.Preset.values()){
            List<String> args=new ArrayList<>(Arrays.asList("--gpu_plugin=xenos","--gpu_plugin","xenos","--keep-option=true",
                    "--gta4_profile_native_detailed_gpu=true","--gta4_native_vector_fonts=true","--gta4_native_max_queued_frames=9"));
            GraphicsLaunchPolicy.apply(args,preset,30,false);
            check(args.contains("--gta4_native_vector_fonts=true"),"Legacy font setting lost");
            GraphicsLaunchPolicy.forOnDevice(args);
            List<String> first=new ArrayList<>(args);
            GraphicsLaunchPolicy.apply(args,preset,30,false);
            GraphicsLaunchPolicy.forOnDevice(args);
            check(first.equals(args),"Applying the policy twice changed launch arguments");
            check(args.contains("--keep-option=true")&&java.util.Collections.frequency(args,"--gpu_plugin=gta4-native")==1
                    &&args.contains("--gta4_draw_distance_scale="+preset.distance)
                    &&args.contains("--gta4_traffic_density_scale="+preset.density),"Preset "+preset.name());
            check(args.stream().noneMatch(arg->arg.contains("xenos")||arg.contains("profile_native")) &&
                    args.contains("--gta4_native_max_queued_frames=2") &&
                    args.contains("--gta4_native_keep_draw_state=true") &&
                    args.contains("--gta4_native_vector_fonts=false") &&
                    !args.contains("--gta4_native_vector_fonts=true") &&
                    args.contains("--gta4_native_batch_texture_uploads=true") &&
                    args.contains("--gta4_native_keep_dynamic_viewport_scissor=true") &&
                    !args.contains("--gta4_native_max_queued_frames=9"),"Native graphics flags");
            GraphicsLaunchPolicy.apply(args,preset,60,false);
            GraphicsLaunchPolicy.forOnDevice(args);
            check(args.contains("--gta4_frame_limit=60") && !args.contains("--gta4_frame_limit=30")
                    && args.contains("--gta4_native_frame_generation=off")
                    && args.contains("--gta4_output_height_cap="+(preset==GraphicsLaunchPolicy.Preset.PERFORMANCE ? "540":"720")),
                    "Native 60 preset "+preset.name());
            GraphicsLaunchPolicy.apply(args,preset,60,true);
            GraphicsLaunchPolicy.forOnDevice(args);
            check(args.contains("--gta4_frame_limit=30") && !args.contains("--gta4_frame_limit=60")
                    && args.contains("--gta4_draw_distance_scale=1.0"),"Safe mode defaults");
        }
    }
    private static void verifyCache(Path temp)throws Exception {
        Path cache=folder(temp,"cache"),work=folder(temp,"cachetest"),objects=folder(work,"objects");
        String id=textHash("recipe")+"-"+textHash("game"),source=textHash("source");
        List<String> names=Arrays.asList("gta4_init.cpp","gta4_register.cpp","gta4_recomp.0.cpp","liberty_hooks.cpp");
        String index=id+"\n"+textHash("header")+"\n";
        for(String name:names)index+=name+" "+source+"\n";
        AtomicRecord.write(work.resolve("translation"),index.getBytes(StandardCharsets.US_ASCII));
        byte[] unit=new byte[64];
        unit[0]=127;unit[1]='E';unit[2]='L';unit[3]='F';unit[4]=2;unit[5]=1;unit[16]=1;unit[18]=(byte)183;
        for(String name:names){
            Path obj=objects.resolve(name+".o");
            Files.write(obj,unit);
            String stamp=textHash(index)+"\n"+name+"\n"+source+"\n"+hash(obj)+"\n";
            AtomicRecord.write(objects.resolve(name+".ok"),stamp.getBytes(StandardCharsets.US_ASCII));
        }
        Files.write(objects.resolve("foreign"),unit);
        BuildCache.keep(cache,work);
        check(directory(objects),"Saved an unexpected file");
        Files.delete(objects.resolve("foreign"));
        BuildCache.keep(cache,work);
        if(cache.toFile().getUsableSpace()>=1L<<30){
            check(Files.notExists(objects),"Object cache was not saved");
            folder(work,"objects");
            BuildCache.restore(cache,work);
            check(Files.notExists(objects.resolve("translation")),"Overwrote a partial build");
            Files.delete(objects);
            BuildCache.restore(cache,work);
        }
        check(BuildCache.verifiedObjects(objects,id,()->false).size()==4,"Complete cache was ignored");
        expectFailure("cancelled cache restore",()->BuildCache.verifiedObjects(objects,id,()->true));
        check(BuildCache.verifiedObjects(objects,id+"new",()->false)==null,"Wrong build identity");
        check(!MobileBuilder.matches(objects,names.get(0),textHash("edited"),textHash(index)),"Changed source");
        Path file=objects.resolve(names.get(0)+".o");
        unit[32]=1;Files.write(file,unit);
        check(BuildCache.verifiedObjects(objects,id,()->false)==null,"Damaged object");
        unit[32]=0;Files.write(file,unit);
        Files.writeString(objects.resolve("translation"),index.replace(names.get(0),"../x"));
        check(BuildCache.verifiedObjects(objects,id,()->false)==null,"Invalid cache entry");
        Files.writeString(objects.resolve("translation"),index);
        Files.delete(file);
        check(BuildCache.verifiedObjects(objects,id,()->false)==null,"Evicted object");
    }
    public static void main(String[] args)throws Exception{
        Path temp=Paths.get(args[0]),game=folder(temp,"game"),input=game.resolve("default.xex");
        verifyFrames(temp);verifyGraphics();verifyCache(temp);
        String grant=textHash("selected");
        String linked="format=1\nrpf_layout=iso\niso_id="+grant+"\n";
        check(IsoRecord.identifier(linked).equals(grant),"ISO identifier");
        check(IsoRecord.identifier("rpf_layout=original\n").isEmpty(),"Full copy");
        expectFailure("missing ISO identifier",()->IsoRecord.identifier("rpf_layout=iso\n"));
        expectFailure("ambiguous storage",()->IsoRecord.identifier(linked+"rpf_layout=original\n"));
        expectFailure("direct document path",()->IsoRecord.identifier(linked.replace(grant,"content://test")));
        expectFailure("duplicate ISO identifier",()->IsoRecord.identifier(linked+"iso_id="+grant+"\n"));
        Path drivers=folder(temp,"drivers");
        Path slot=folder(drivers,VerifiedTurnipZ.DIRECTORY);
        AtomicRecord.write(slot.resolve("meta.json"),new byte[]{1});
        expectFailure("corrupt installed driver",()->VerifiedTurnipZ.alreadyInstalled(drivers));
        // An occupied slot must fail locally before opening any connections.
        expectFailure("overwriting a different installed driver",()->VerifiedTurnipZ.downloadAndInstall(drivers));
        check(Files.size(slot.resolve("meta.json"))==1,"Modified another driver");
        expectFailure("missing update",()->inputId(game));
        AtomicRecord.write(input,"fixture".getBytes(StandardCharsets.UTF_8));
        AtomicRecord.write(game.resolve("default.xexp"),new byte[]{0x4});
        String id=inputId(game);
        AtomicRecord.write(game.resolve("default.xexp"),new byte[]{0x5});
        check(!id.equals(inputId(game)),"Game and update identity");
        expectFailure("truncated module",()->MobileLink.validate(input.toFile()));
        expectFailure("bad marker",()->BuildReceipt.open(temp,game));
        expectFailure("invalid setup path",()->folder(game,".."));
        expectFailure("unapproved directory",()->BuildKit.discard(game,"../game"));
        expectFailure("stopped setup",()->BuildKit.active(()->true));
        expectFailure("invalid update",()->TitleUpdate.prepare(input,false,false,()->false));
        expectFailure("invalid raw update",()->TitleUpdate.prepare(input,false,true,()->false));
        Path zip=temp.resolve("update.zip");
        try(ZipOutputStream out=new ZipOutputStream(Files.newOutputStream(zip))){
            out.putNextEntry(new ZipEntry("../unexpected"));
            out.write(new byte[3715072]);out.closeEntry();
        }
        String before=hash(zip);
        expectFailure("wrong region",()->TitleUpdate.prepare(zip,true,false,()->false));
        check(hash(zip).equals(before)&&Files.notExists(temp.resolve("unexpected")),"Unexpected ZIP write");
        Path work=folder(temp,"work"),generated=folder(work,"generated");
        check(MobileGenerator.restore(work,id,()->false)==null,"Missing build record");
        AtomicRecord.write(work.resolve("translation"),(id+"\n").getBytes(StandardCharsets.US_ASCII));
        check(MobileGenerator.restore(work,id,()->false)==null,"Incomplete translation");
        if(args.length>1){
            Path update=Files.copy(Paths.get(args[1]),temp.resolve("provided.zip"));
            TitleUpdate.prepare(update,true,false,()->false);
            TitleUpdate.prepare(update,false,false,()->false);
            check(Files.size(update)==3715072,"Matching update not selected");
            System.out.println("Title Update 8 package selection passed.");
        }
        System.out.println("Graphics, frame settings, input validation and recovery checks passed.");
    }
}
