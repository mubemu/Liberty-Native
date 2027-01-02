package com.libertyrecomp;

import java.io.IOException;

/** No URI, path, file descriptor or provider details are read from game storage. */
final class IsoRecord {
    private IsoRecord(){}
    static String identifier(String record)throws IOException{
        boolean linked=false,layout=false;
        String id=null;
        for(String line:record.split("\n")){
            if(line.startsWith("rpf_layout=")){
                if(layout)throw invalid();
                layout=true;
                linked=line.equals("rpf_layout=iso");
            }else if(line.startsWith("iso_id=")){
                if(id!=null||!line.matches("iso_id=[a-f0-9]{64}"))throw invalid();
                id=line.substring(7);
            }
        }
        if(linked!=(id!=null))throw invalid();
        return linked?id:"";
    }
    private static IOException invalid(){
        return new IOException("The ISO link is incomplete. Select the disc and update again.");
    }
}
