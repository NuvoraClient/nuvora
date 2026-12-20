import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.mssmb2.*;
import com.hierynomus.smbj.*;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.share.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** A single read-only operation. No login, host, or file name is passed on the command line. */
public final class NuvoraShare {
  private static String read(BufferedReader in) throws IOException {
    return new String(Base64.getDecoder().decode(in.readLine()), StandardCharsets.UTF_8);
  }
  private static boolean valid(String name) {
    return !name.isBlank() && !name.matches(".*[\\\\/:*?\"<>|\\p{Cntrl}].*") &&
      !name.endsWith(".") && !name.endsWith(" ") && name.length() <= 255;
  }
  private static void ensureRegular(DiskEntry item) throws IOException {
    if ((item.getFileInformation().getBasicInformation().getFileAttributes() &
         FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue()) != 0) throw new IOException();
  }
  static Directory directory(DiskShare share, String path) {
    return share.openDirectory(path,EnumSet.of(AccessMask.FILE_LIST_DIRECTORY,AccessMask.FILE_READ_ATTRIBUTES),
      null,SMB2ShareAccess.ALL,SMB2CreateDisposition.FILE_OPEN,EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT));
  }
  private static void list(DiskShare share, String root, boolean check) throws IOException {
    var queue=new ArrayDeque<String>();
    queue.add("");
    int folders=0, files=0;
    while(!queue.isEmpty()){
      if(++folders>4096)throw new IOException();
      String parent=queue.remove();
      try(var dir=directory(share,root+parent)){
        ensureRegular(dir);
        for(var item:dir){
          if(check)return;
          String name=item.getFileName();
          if(!valid(name) || (item.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue())!=0)continue;
          String path=parent+name;
          if(path.length()>2048)continue;
          if((item.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue())!=0){
            if(queue.size()>4096)throw new IOException();
            queue.add(path+"\\");
          }else if(name.matches("(?i).+\\.(mp4|mkv|avi|m4v|ts|mov|webm|m2ts|mpg|mpeg)") && item.getEndOfFile()>0){
            if(++files>250000)throw new IOException();
            System.out.println(Base64.getEncoder().encodeToString(path.replace('\\','/').getBytes(StandardCharsets.UTF_8)));
            if(System.out.checkError())throw new IOException();
          }
        }
      }
    }
  }
  private static void stream(DiskShare share, String file, String range) throws IOException {
    try(var handle=share.openFile(file,EnumSet.of(AccessMask.FILE_READ_DATA,AccessMask.FILE_READ_ATTRIBUTES),
          null,SMB2ShareAccess.ALL,SMB2CreateDisposition.FILE_OPEN,EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT))){
      ensureRegular(handle);
      long size=handle.getLength(),start=0,end=size-1;
      if(!range.isEmpty()){
        String[] parts=range.substring(6).split("-",-1);
        if(parts[0].isEmpty())start=Math.max(0,size-Long.parseLong(parts[1]));
        else{
          start=Long.parseLong(parts[0]);
          if(!parts[1].isEmpty())end=Math.min(end,Long.parseLong(parts[1]));
        }
      }
      var out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out)));
      out.writeLong(size);out.writeLong(start);out.writeLong(end);out.flush();
      byte[] buffer=new byte[65536];
      while(start<=end){
        int read=handle.read(buffer,start,0,(int)Math.min(buffer.length,end-start+1));
        if(read<=0)throw new EOFException();
        out.write(buffer,0,read);
        start+=read;
      }
      out.flush();
    }
  }
  public static void main(String[] args) {
    try{
      var input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII));
      String host=read(input), user=read(input), password=read(input), base=read(input),
        action=read(input), relative=read(input), range=read(input);
      String[] parts=base.split("/");
      for(String part:parts)if(!valid(part))throw new IOException();
      var config=SmbConfig.builder().withSigningRequired(true).withDfsEnabled(false)
        .withTimeout(12,TimeUnit.SECONDS).withSoTimeout(15,TimeUnit.SECONDS).build();
      try(var client=new SMBClient(config);var connection=client.connect(host,445)){
        int at=user.indexOf('\\');
        var auth=new AuthenticationContext(user.substring(at+1),password.toCharArray(),at<0?"":user.substring(0,at));
        try(var session=connection.authenticate(auth);var share=(DiskShare)session.connectShare(parts[0])){
          String root="";
          for(int i=1;i<parts.length;i++){
            root+=parts[i];
            try(var dir=directory(share,root)){ensureRegular(dir);}
            root+="\\";
          }
          if(action.equals("read")){
            String[] path=relative.split("/");
            for(int i=0;i<path.length;i++){
              if(!valid(path[i]))throw new IOException();
              root+=path[i];
              if(i<path.length-1){
                try(var dir=directory(share,root)){ensureRegular(dir);}
                root+="\\";
              }
            }
            stream(share,root,range);
          }else list(share,root,action.equals("test"));
        }
      }
    }catch(Exception e){System.exit(1);}
  }
}
