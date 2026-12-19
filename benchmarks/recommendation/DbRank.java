import java.io.*;
import java.lang.management.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import com.sun.net.httpserver.*;

class DbRank {
    static Connection connect(String schema)throws Exception{
        var url="jdbc:mysql://127.0.0.1:"+System.getenv("REC_PORT")+"/"+schema+"?useSSL=false&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true&serverTimezone=UTC&connectTimeout=10000&socketTimeout=60000";
        var c=DriverManager.getConnection(url,"rec_lab",System.getenv("REC_SECRET"));
        try(var s=c.createStatement();var r=s.executeQuery("SELECT @@datadir")){
            r.next();Rank.must(Path.of(r.getString(1)).toRealPath().equals(Path.of(System.getenv("REC_DATA")).toRealPath()),"private data directory");
        }
        return c;
    }
    static void seed()throws Exception{
        try(var c=connect("");var s=c.createStatement()){
            s.execute("CREATE DATABASE rec CHARACTER SET utf8mb4");s.execute("USE rec");
            s.execute("CREATE TABLE people(id INT PRIMARY KEY,birth DATE,gender CHAR(1),mbti CHAR(4),detail VARCHAR(250), KEY cohort(gender,birth))");
            s.execute("CREATE TABLE places(id INT PRIMARY KEY,info TEXT,lo BIGINT NOT NULL,hi BIGINT NOT NULL)");
            try(var p=c.prepareStatement("INSERT INTO people VALUES (?,?,?,?,?)")){
                for(var x:Rank.people(10000,false)){p.setInt(1,x.id());p.setString(2,x.birth().toString());p.setString(3,x.gender());p.setString(4,x.mbti());p.setString(5,x.detail());p.addBatch();}p.executeBatch();
            }
            try(var p=c.prepareStatement("INSERT INTO places VALUES (?,?,?,?)")){
                for(var x:Rank.places(5000,false)){p.setInt(1,x.id());p.setString(2,x.info());p.setLong(3,x.mask().low());p.setLong(4,x.mask().high());p.addBatch();}p.executeBatch();
            }
            s.execute("ANALYZE TABLE people,places");
        }
    }
    static final List<String> MODES=List.of("allSort","allHeap","allProjection","cohortScan","cohortIndex","cohortFullHeap","cohortFinal","placeText","placeMask");
    static final List<String> HTTP=List.of("allSort","cohortIndex","cohortFullHeap","cohortFinal","placeText","placeMask");
    static String sql(String v){
        if(v.equals("placeText"))return "SELECT id,info FROM places";
        if(v.equals("placeMask")){
            String lo="(lo & "+Rank.MASK.low()+")",hi="(hi & "+Rank.MASK.high()+")";
            return "SELECT id,(BIT_COUNT("+lo+")+BIT_COUNT("+hi+")) score FROM places WHERE "+lo+"<>0 OR "+hi+"<>0 ORDER BY score DESC,id ASC LIMIT 21";
        }
        boolean projection=v.equals("allProjection")||v.equals("cohortFinal");
        String table=v.equals("cohortScan")?"people IGNORE INDEX(cohort)":v.startsWith("cohort")?"people FORCE INDEX(cohort)":"people";
        return "SELECT id,birth,gender,mbti"+(projection?"":",detail")+" FROM "+table+
            (v.startsWith("cohort")?" WHERE gender='M' AND birth BETWEEN '1990-06-15' AND '2000-06-15'":"");
    }
    record Output(byte[] body,List<Rank.Hit> hits,int rows,int calls,String detailsql){}
    static Output run(Connection c,String v)throws Exception{
        boolean place=v.startsWith("place"),heap=Set.of("allHeap","cohortFullHeap","cohortFinal").contains(v);
        var details=new HashMap<Integer,String>();var hits=new ArrayList<Rank.Hit>();
        var q=new PriorityQueue<Rank.Hit>(12,Rank.USERS.reversed());
        int rows=0,calls=1;String detailsql="";
        try(var stmt=c.createStatement();var r=stmt.executeQuery(sql(v))){
            while(r.next()){
                rows++;int id=r.getInt(1);
                if(place){
                    if(v.equals("placeMask"))hits.add(new Rank.Hit(id,r.getInt(2)));
                    else{
                        String info=r.getString(2);details.put(id,info);
                        var p=new Rank.Place(id,info,null);int score=Rank.kw(p,false);
                        if(score>0)hits.add(new Rank.Hit(id,score));
                    }
                }else{
                    var b=r.getDate(2).toLocalDate();
                    var h=Rank.userHit(new Rank.Person(id,b,r.getString(3),r.getString(4),""));
                    if(heap)Rank.offer(q,h,12,Rank.USERS);else hits.add(h);
                    if(!Set.of("allProjection","cohortFinal").contains(v))details.put(id,r.getString(5));
                }
            }
        }
        if(heap)hits.addAll(q);
        List<Rank.Hit> ranked=Rank.top(hits,place?21:12,false,place?Rank.PLACES:Rank.USERS);
        if(details.isEmpty()&&!ranked.isEmpty()){
            calls++;
            String ids=String.join(",",ranked.stream().map(h->Integer.toString(h.id())).toList());
            detailsql="SELECT id,"+(place?"info FROM places":"detail FROM people")+" WHERE id IN ("+ids+")";
            try(var stmt=c.createStatement();var r=stmt.executeQuery(detailsql)){
                while(r.next()){rows++;details.put(r.getInt(1),r.getString(2));}
            }
        }
        // Generated detail text uses neither control characters nor quotes.
        var json=new StringJoiner(",","[","]");
        for(var h:ranked)json.add("{\"id\":"+h.id()+",\"score\":"+h.score()+",\"detail\":\""+details.get(h.id())+"\"}");
        return new Output(json.toString().getBytes(StandardCharsets.UTF_8),ranked,rows,calls,detailsql);
    }
    static String digest(byte[] x)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(x));}
    static long[] handlers(Connection c)throws Exception{
        long[] h=new long[6];int i=0;
        try(var s=c.createStatement();var r=s.executeQuery("SELECT VARIABLE_VALUE FROM performance_schema.session_status WHERE VARIABLE_NAME IN ('Handler_read_first','Handler_read_key','Handler_read_next','Handler_read_prev','Handler_read_rnd','Handler_read_rnd_next') ORDER BY VARIABLE_NAME")){
            while(r.next())h[i++]=r.getLong(1);
        }
        Rank.must(i==6,"handler instrumentation unavailable");
        return h;
    }
    static long cpu(){return ((com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();}
    static void plan(Connection c,PrintWriter w,String v,String query)throws Exception{
        w.println(v+" "+query);
        try(var stmt=c.createStatement();var r=stmt.executeQuery("EXPLAIN ANALYZE "+query)){while(r.next())w.println(r.getString(1));}
    }
    static void db(int rep,Path dir)throws Exception{
        try(var c=connect("rec");var plans=new PrintWriter(Files.newBufferedWriter(dir.resolve("plans-"+rep+".txt")));
            var w=new PrintWriter(Files.newBufferedWriter(dir.resolve("db-"+rep+".csv")))){
            w.println("variant,iteration,ns,java_cpu_ns,rows_to_java,queries,response_bytes,sha256,ids,handler_first,handler_key,handler_next,handler_prev,handler_rnd,handler_rnd_next");
            var hashes=new HashMap<String,String>();var groups=new ArrayList<>(MODES);Collections.rotate(groups,rep*3);
            try(var s=c.createStatement();var r=s.executeQuery("SELECT VERSION(),@@innodb_buffer_pool_size,@@datadir")){
                r.next();plans.printf("MySQL %s, buffer pool %s bytes, private datadir checked%n",r.getString(1),r.getString(2));
            }
            for(var v:groups){
                String group=v.startsWith("cohort")?"cohort":v.startsWith("place")?"place":"all";
                for(int i=-3;i<5;i++){
                    long[] h1=handlers(c);long cpu=cpu(),t=System.nanoTime();
                    var o=run(c,v);long dt=System.nanoTime()-t,dc=cpu()-cpu;long[] h2=handlers(c);
                    String hash=digest(o.body);var prev=hashes.putIfAbsent(group,hash);
                    Rank.must(prev==null||prev.equals(hash),"same policy SQL output "+v);
                    if(i==0){plan(c,plans,v,sql(v));if(!o.detailsql.isEmpty())plan(c,plans,v,o.detailsql);}
                    if(i>=0||i==-3){
                        String ids=String.join("|",o.hits.stream().map(h->Integer.toString(h.id())).toList());
                        w.printf("%s,%d,%d,%d,%d,%d,%d,%s,%s",v,i,dt,dc,o.rows,o.calls,o.body.length,hash,ids);
                        for(int j=0;j<h1.length;j++)w.print(","+(h2[j]-h1[j]));w.println();
                    }
                }
                w.flush();plans.flush();
            }
        }
    }
    static void serve(Path ready)throws Exception{
        var srv=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),128);
        var pool=new ArrayBlockingQueue<Connection>(10);for(int i=0;i<10;i++)pool.add(connect("rec"));
        srv.setExecutor(Executors.newFixedThreadPool(20));
        srv.createContext("/",ex->{
            Connection c=null;
            try{
                String key=ex.getRequestURI().getPath().substring(1);
                if(!HTTP.contains(key)){ex.sendResponseHeaders(404,-1);return;}
                c=pool.take();byte[] body=run(c,key).body;ex.getResponseHeaders().set("Content-Type","application/json");
                ex.sendResponseHeaders(200,body.length);ex.getResponseBody().write(body);
            }catch(Exception e){System.err.println(e.getClass().getSimpleName());try{ex.sendResponseHeaders(500,-1);}catch(Exception ignored){}}
            finally{if(c!=null)pool.offer(c);ex.close();}
        });
        srv.start();Files.writeString(ready,""+srv.getAddress().getPort());
    }
    public static void main(String[] args)throws Exception{
        switch(args[0]){case "seed"->seed();case "db"->db(Integer.parseInt(args[1]),Path.of(args[2]));case "serve"->serve(Path.of(args[1]));default->throw new IllegalArgumentException();}
    }
}
