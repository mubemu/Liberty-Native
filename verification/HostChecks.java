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
            List<String> args=new ArrayList<>(Arrays.asList("--gpu_plugin=gta4-native","--keep-option=true",
                    "--gta4_profile_native_detailed_gpu=true","--gta4_native_max_queued_frames=9"));
            GraphicsLaunchPolicy.apply(args,preset,30,false);
            GraphicsLaunchPolicy.forOnDevice(args);
            List<String> first=new ArrayList<>(args);
            GraphicsLaunchPolicy.apply(args,preset,30,false);
            GraphicsLaunchPolicy.forOnDevice(args);
            check(first.equals(args),"Applying the policy twice changed launch arguments");
            check(args.contains("--keep-option=true")&&args.contains("--gpu_plugin=xenos")
                    &&args.contains("--gta4_draw_distance_scale="+preset.distance)
                    &&args.contains("--gta4_traffic_density_scale="+preset.density),"Preset "+preset.name());
            check(args.stream().noneMatch(arg->arg.contains("gta4-native")||arg.contains("profile_native")
                    ||arg.contains("native_max_queued")),"Unsupported graphics flags");
        }
    }
    public static void main(String[] args)throws Exception{
        Path temp=Paths.get(args[0]),game=folder(temp,"game"),input=game.resolve("default.xex");
        verifyFrames(temp);verifyGraphics();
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
