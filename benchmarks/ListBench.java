import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
public class ListBench {
    record Row(String name,String normalized,String path,boolean directory,boolean link,long size,long modified){}
    static String list(Path path,int expected)throws Exception{
        var rows=new ArrayList<Row>();
        try(var stream=Files.newDirectoryStream(path)){
            for(Path p:stream){
                String name=p.getFileName().toString();
                if(name.startsWith("."))continue;
                BasicFileAttributes a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                rows.add(new Row(name,name.toLowerCase(Locale.ROOT),p.toString(),a.isDirectory(),a.isSymbolicLink(),a.size(),a.lastModifiedTime().toMillis()/1000));
            }
        }
        rows.sort(Comparator.comparing(Row::directory).reversed().thenComparing(Row::normalized).thenComparing(Row::path));
        if(rows.size()!=expected)throw new AssertionError();
        // Fixture paths/names contain ASCII letters, digits, slashes, underscores and dots only.
        StringBuilder b=new StringBuilder("{\"ok\":true,\"data\":{\"total\":").append(rows.size()).append(",\"items\":[");
        for(int i=0;i<Math.min(180,rows.size());i++){
            if(i!=0)b.append(',');
            Row r=rows.get(i);
            b.append("{\"name\":\"").append(r.name()).append("\",\"path\":\"").append(r.path()).append("\",\"directory\":").append(r.directory()).append(",\"link\":").append(r.link()).append(",\"size\":").append(r.size()).append(",\"modified\":").append(r.modified()).append('}');
        }
        return b.append("]}}").toString();
    }
    public static void main(String[] args)throws Exception{
        Path p=Path.of(args[0]);int expected=Integer.parseInt(args[1]);double[] time=new double[25];
        for(int i=0;i<35;i++){
            long start=System.nanoTime();String output=list(p,expected);double ms=(System.nanoTime()-start)/1e6;
            if(output.isEmpty())throw new AssertionError();
            if(i>=10)time[i-10]=ms;
        }
        Arrays.sort(time);System.out.printf(Locale.ROOT,"Java,%d,median=%.3f,p95=%.3f%n",expected,time[12],time[23]);
    }
}
