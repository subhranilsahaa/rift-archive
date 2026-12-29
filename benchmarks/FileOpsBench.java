import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.io.InputStream;
import java.util.*;
import java.nio.charset.StandardCharsets;

public class FileOpsBench {
    static void checksum(Path path,MessageDigest digest)throws Exception {
        if(Files.isDirectory(path)){
            try(var stream=Files.list(path)){
                for(var p:stream.sorted().toList()){
                    digest.update(p.getFileName().toString().getBytes(StandardCharsets.UTF_8));
                    checksum(p,digest);
                }
            }
        }else{
            try(InputStream in=Files.newInputStream(path)){
                byte[] buf=new byte[65536];
                for(int n;(n=in.read(buf))!=-1;)digest.update(buf,0,n);
            }
        }
    }
    static byte[] digest(Path path)throws Exception {
        var hash=MessageDigest.getInstance("SHA-256");
        checksum(path,hash);return hash.digest();
    }
    static void copy(Path source,Path target)throws Exception{
        if(!Files.isDirectory(source)){Files.copy(source,target);return;}
        Files.walkFileTree(source,new SimpleFileVisitor<Path>(){
            @Override public FileVisitResult preVisitDirectory(Path p,BasicFileAttributes attrs)throws java.io.IOException{
                Files.createDirectory(target.resolve(source.relativize(p)));return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path p,BasicFileAttributes attrs)throws java.io.IOException{
                Files.copy(p,target.resolve(source.relativize(p)));return FileVisitResult.CONTINUE;
            }
        });
    }
    static void remove(Path target)throws Exception{
        if(!Files.isDirectory(target)){Files.delete(target);return;}
        try(var stream=Files.walk(target)){
            for(var p:stream.sorted(Comparator.reverseOrder()).toList())Files.delete(p);
        }
    }
    public static void main(String[] args)throws Exception {
        Path root=Path.of(args[0]);Path src=root.resolve("source"),dst=root.resolve("java-dst");
        Files.createDirectory(dst);
        for(String[] work:new String[][]{
            {"copy","large.bin","copy_large_64MiB"},{"copy","tree","copy_tree_1000x4KiB"},
            {"move","large.bin","move_large_same_volume"},{"move","tree","move_tree_same_volume"}}){
            String op=work[0];Path source=src.resolve(work[1]),target=dst.resolve(work[1]);
            byte[] expected=digest(source);double[] times=new double[15];
            for(int i=0;i<20;i++){
                long start=System.nanoTime();
                if(op.equals("copy"))copy(source,target);else Files.move(source,target);
                double ms=(System.nanoTime()-start)/1e6;
                if(!Arrays.equals(digest(target),expected))throw new AssertionError("destination corrupted");
                if(op.equals("move")){
                    if(Files.exists(source))throw new AssertionError("source retained");
                    Files.move(target,source);
                }else{
                    if(!Files.exists(source))throw new AssertionError("source removed");
                    remove(target);
                }
                if(i>=5)times[i-5]=ms;
            }
            Arrays.sort(times);
            System.out.printf(Locale.ROOT,"Java %s: median=%.3f,p95=%.3f%n",work[2],times[7],times[14]);
        }
        Files.delete(dst);
    }
}
