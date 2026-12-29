import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
public class SearchBench {
    record Row(String name,String lower,String path,boolean dir,long size,long mtime){}
    static ArrayList<Row> scan(Path root)throws Exception{
        ArrayList<Row> rows=new ArrayList<>();
        Files.walkFileTree(root,new SimpleFileVisitor<Path>(){
            @Override public FileVisitResult preVisitDirectory(Path p,BasicFileAttributes a){
                if(!p.equals(root))add(p,a);return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path p,BasicFileAttributes a){
                if(a.isRegularFile())add(p,a);return FileVisitResult.CONTINUE;
            }
            void add(Path p,BasicFileAttributes a){String n=p.getFileName().toString();rows.add(new Row(n,n.toLowerCase(Locale.ROOT),p.toString(),a.isDirectory(),a.size(),a.lastModifiedTime().toMillis()/1000));}
        });
        return rows;
    }
    static String search(List<Row> index,int expected,String term){
        var results=new ArrayList<Row>();
        String q=term.toLowerCase(Locale.ROOT);
        for(var r:index)if(r.lower().contains(q))results.add(r);
        if(results.size()!=expected)throw new AssertionError("count "+results.size());
        results.sort(Comparator.comparing(Row::dir).reversed().thenComparing(Row::lower).thenComparing(Row::path));
        StringBuilder b=new StringBuilder("{\"items\":[");
        for(int i=0;i<Math.min(256,results.size());i++){
            if(i!=0)b.append(',');
            Row r=results.get(i);
            b.append("{\"name\":\"").append(r.name()).append("\",\"path\":\"").append(r.path()).append("\",\"directory\":").append(r.dir()).append(",\"size\":").append(r.size()).append(",\"modified\":").append(r.mtime()).append(",\"added\":").append(r.mtime()).append(",\"mime\":\"text/plain\"}");
        }
        return b.append("],\"total\":").append(results.size()).append('}').toString();
    }
    static void summary(String n,double[] v){Arrays.sort(v);System.out.printf(Locale.ROOT,"%s: median=%.3f,p95=%.3f%n",n,v[12],v[23]);}
    public static void main(String[] args)throws Exception{
        Path p=Path.of(args[0]);int expected=Integer.parseInt(args[1]);double[] scan=new double[25],cached=new double[25];
        for(int i=0;i<35;i++){
            long start=System.nanoTime();var index=scan(p);var a=search(index,expected,"madan");double first=(System.nanoTime()-start)/1e6;
            start=System.nanoTime();var b=search(index,expected,"MADAN");double fast=(System.nanoTime()-start)/1e6;
            if(a.isEmpty()||b.isEmpty())throw new AssertionError();
            if(i>=10){scan[i-10]=first;cached[i-10]=fast;}
        }
        summary("Java recursive scan + query",scan);summary("Java cached indexed query",cached);
    }
}
