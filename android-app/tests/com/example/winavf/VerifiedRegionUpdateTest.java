package com.example.winavf;

import com.example.winavf.storage.VerifiedRegionUpdate;
import java.io.*;
import java.nio.file.*;
import java.util.Arrays;

/** Disposable host fixtures; injected directory sync does not certify power-loss durability. */
public final class VerifiedRegionUpdateTest {
    private static final class PowerLoss extends Error {}
    private static void check(boolean ok) { if(!ok) throw new AssertionError(); }
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("uavf-esp-transaction-");
        try {
            byte[] original=new byte[4096],candidate=new byte[4096];
            Arrays.fill(original,(byte)7);Arrays.fill(candidate,(byte)11);
            File disk=root.resolve("disk.raw").toFile(),source=root.resolve("candidate.raw").toFile();
            Files.write(disk.toPath(),original);Files.write(source.toPath(),candidate);
            String expected=VerifiedRegionUpdate.digest(source,1024,1024);
            File dir=root.resolve("journal").toFile();
            // Synchronization failures must precede any modification of the disk.
            boolean failed=false;
            try { new VerifiedRegionUpdate(d->{throw new IOException("directory fsync unavailable");})
                    .update(disk,source,1024,1024,expected,dir); }
            catch(IOException e) { failed=true; }
            check(failed&&Arrays.equals(original,Files.readAllBytes(disk.toPath())));
            int[] syncs={0};
            var normal=new VerifiedRegionUpdate(d->syncs[0]++);
            normal.update(disk,source,1024,1024,expected,dir);
            byte[] after=Files.readAllBytes(disk.toPath());
            for(int i=0;i<after.length;i++)check(after[i]==(i>=1024&&i<2048?(byte)11:(byte)7));
            check(syncs[0]>=3);
            check(normal.recover(disk,dir).equals("NO_PENDING_UPDATE"));
            Files.write(disk.toPath(),original);
            int[] count={0};
            var interrupted=new VerifiedRegionUpdate(d->{
                if(++count[0]==2) {
                    try(var file=new RandomAccessFile(disk,"rw")) {
                        file.seek(1500);file.write(new byte[]{1,2,3});file.getFD().sync();
                    }
                    throw new PowerLoss();
                }
            });
            try { interrupted.update(disk,source,1024,1024,expected,dir);throw new AssertionError(); }
            catch(PowerLoss expectedCrash) {}
            check(!Arrays.equals(original,Files.readAllBytes(disk.toPath())));
            check(normal.recover(disk,dir).equals("RESTORED_VERIFIED_BACKUP"));
            check(Arrays.equals(original,Files.readAllBytes(disk.toPath())));
            // A fully written candidate survives a crash before journal retirement.
            var completed=new VerifiedRegionUpdate(d->{
                if(++count[0]==2) {
                    try(var file=new RandomAccessFile(disk,"rw")) {
                        file.seek(1024);file.write(candidate,1024,1024);file.getFD().sync();
                    }
                    throw new PowerLoss();
                }
            });
            count[0]=0;
            try { completed.update(disk,source,1024,1024,expected,dir);throw new AssertionError(); }
            catch(PowerLoss expectedCrash) {}
            check(normal.recover(disk,dir).equals("COMPLETED_VERIFIED_UPDATE"));
            check(Arrays.equals(after,Files.readAllBytes(disk.toPath())));
            Files.write(disk.toPath(),original);
            // A damaged backup must never be copied over the current disk.
            count[0]=0;
            try { interrupted.update(disk,source,1024,1024,expected,dir);throw new AssertionError(); }
            catch(PowerLoss expectedCrash) {}
            File[] backups=dir.listFiles((parent,name)->name.startsWith("platform-esp-backup-"));
            check(backups!=null&&backups.length==1);
            File backup=backups[0];
            byte[] backupBytes=Files.readAllBytes(backup.toPath());
            try(var file=new RandomAccessFile(backup,"rw")) {file.write(123);}
            byte[] damaged=Files.readAllBytes(disk.toPath());
            failed=false;
            try { normal.recover(disk,dir); } catch(IOException e) {failed=true;}
            check(failed&&Arrays.equals(damaged,Files.readAllBytes(disk.toPath())));
            Files.write(backup.toPath(),backupBytes);
            normal.recover(disk,dir);
            // A mismatched disk identity must not trigger rollback into a different disk.
            count[0]=0;
            try { interrupted.update(disk,source,1024,1024,expected,dir);throw new AssertionError(); }
            catch(PowerLoss expectedCrash) {}
            try(var file=new RandomAccessFile(disk,"rw")) {file.seek(0);file.write(99);}
            byte[] replaced=Files.readAllBytes(disk.toPath());
            failed=false;
            try { normal.recover(disk,dir); } catch(IOException e) {failed=true;}
            check(failed&&Arrays.equals(replaced,Files.readAllBytes(disk.toPath())));
            File rawFirmware = root.resolve("firmware.fd").toFile();
            Files.write(rawFirmware.toPath(), Arrays.copyOfRange(candidate, 1024, 2048));
            Files.write(disk.toPath(), original);
            normal.update(disk, rawFirmware, 1024, 0, 1024, expected, root.resolve("control-journal").toFile());
            check(Arrays.equals(after, Files.readAllBytes(disk.toPath())));
            System.out.println("VERIFIED_REGION_UPDATE_TEST=PASS (host fault fixtures, not hardware durability)");
        } finally {
            try(var files=Files.walk(root)) {
                for(Path p:files.sorted(java.util.Comparator.reverseOrder()).toList())Files.delete(p);
            }
        }
    }
}
