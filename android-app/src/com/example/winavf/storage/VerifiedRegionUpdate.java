// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.storage;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Crash-recoverable, fixed-region update. Caller must exclusively own a stopped disk.
 * Directory durability is mandatory: unsupported filesystems fail before disk writes. */
public final class VerifiedRegionUpdate {
    @FunctionalInterface public interface DirectorySync { void sync(File directory) throws IOException; }
    private final DirectorySync durability;
    public VerifiedRegionUpdate() {
        this(directory -> {
            try (var channel=FileChannel.open(directory.toPath(), StandardOpenOption.READ)) {
                channel.force(true);
            }
        });
    }
    /** Injection is for host filesystem fault tests, never used by the Android caller. */
    public VerifiedRegionUpdate(DirectorySync durability) { this.durability=durability; }

    public String recover(File disk, File directory) throws IOException {
        File intent=intent(disk,directory);
        if(!intent.exists()) return "NO_PENDING_UPDATE";
        if(intent.length()>2048) throw new IOException("Invalid ESP update intent");
        String[] fields=new String(java.nio.file.Files.readAllBytes(intent.toPath()),StandardCharsets.US_ASCII).split("\n");
        if(fields.length!=9 || !"UAVF_REGION_V1".equals(fields[0])
                || !hash(fields[1]+"\n"+fields[2]+"\n"+fields[3]+"\n"+fields[4]+"\n"+fields[5]+"\n"+fields[6]+"\n"+fields[7]).equals(fields[8]))
            throw new IOException("ESP update intent checksum mismatch");
        long bytes=number(fields[1]),offset=number(fields[2]),length=number(fields[3]);
        bounds(disk,offset,length);
        if(disk.length()!=bytes || !identity(disk,offset).equals(fields[4])
                || !fields[5].matches("[A-F0-9]{64}") || !fields[6].matches("[A-F0-9]{64}")
                || !pathIdentity(disk).equals(fields[7]))
            throw new IOException("ESP update intent does not match this disk");
        File backup=backup(directory,fields[5]);
        if(!backup.isFile() || backup.length()!=length || !digest(backup,0,length).equals(fields[5]))
            throw new IOException("Verified ESP rollback backup unavailable");
        String actual=digest(disk,offset,length);
        String result;
        if(actual.equals(fields[6])) result="COMPLETED_VERIFIED_UPDATE";
        else if(actual.equals(fields[5])) result="ORIGINAL_REGION_INTACT";
        else {
            // Verify the directory durability mechanism before any recovery write.
            durability.sync(directory);
            copy(backup,0,disk,offset,length);
            if(!digest(disk,offset,length).equals(fields[5])) throw new IOException("ESP recovery readback failed");
            result="RESTORED_VERIFIED_BACKUP";
        }
        java.nio.file.Files.delete(intent.toPath());
        durability.sync(directory);
        return result;
    }

    public String update(File disk, File candidate, long offset, long length, String expected,
                         File directory) throws IOException {
        return update(disk, candidate, offset, offset, length, expected, directory);
    }

    public String update(File disk, File candidate, long offset, long sourceOffset, long length,
                         String expected, File directory) throws IOException {
        bounds(disk,offset,length);
        if(!directory.isDirectory()&&!directory.mkdirs()) throw new IOException("Cannot create ESP journal directory");
        recover(disk,directory);
        expected=expected.toUpperCase(java.util.Locale.ROOT);
        if(!expected.matches("[A-F0-9]{64}") || sourceOffset < 0 || sourceOffset > candidate.length()
                || length > candidate.length() - sourceOffset
                || !digest(candidate,sourceOffset,length).equals(expected)) throw new IOException("Candidate ESP hash mismatch");
        String old=digest(disk,offset,length);
        if(old.equals(expected)) return "UNCHANGED SHA256="+old;
        File rollback=backup(directory,old);
        if(!rollback.exists()) copy(disk,offset,rollback,0,length);
        if(rollback.length()!=length || !digest(rollback,0,length).equals(old)) throw new IOException("ESP backup verification failed");
        // Persist backup directory entry before publishing the intent.
        durability.sync(directory);
        String body=disk.length()+"\n"+offset+"\n"+length+"\n"+identity(disk,offset)+"\n"+old+"\n"+expected+"\n"+pathIdentity(disk);
        File intent=intent(disk,directory), staged=new File(directory,intent.getName()+".tmp");
        try(var out=new FileOutputStream(staged)) {
            out.write(("UAVF_REGION_V1\n"+body+"\n"+hash(body)+"\n").getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
        }
        // A non-atomic journal publication is not an acceptable fallback.
        java.nio.file.Files.move(staged.toPath(),intent.toPath(),StandardCopyOption.ATOMIC_MOVE);
        durability.sync(directory);
        try {
            copy(candidate,sourceOffset,disk,offset,length);
            if(!digest(disk,offset,length).equals(expected)) throw new IOException("ESP update readback failed");
            recover(disk,directory);
            return "UPDATED OLD_SHA256="+old+" NEW_SHA256="+expected+" BACKUP="+rollback.getAbsolutePath();
        } catch(IOException failure) {
            try { recover(disk,directory); }
            catch(IOException recovery) { failure.addSuppressed(recovery); }
            throw failure;
        }
    }
    private static void bounds(File disk,long offset,long length)throws IOException {
        if(!disk.isFile() || offset<512 || length<=0 || offset>disk.length() || length>disk.length()-offset)
            throw new IOException("Unsafe fixed-region update bounds");
    }
    private static long number(String value)throws IOException {
        try { return Long.parseLong(value); }
        catch(NumberFormatException error) { throw new IOException("Invalid ESP update offset",error); }
    }
    private static File backup(File directory,String digest) { return new File(directory,"platform-esp-backup-"+digest+".bin"); }
    private static File intent(File disk,File directory)throws IOException { return new File(directory,"esp-update-"+pathIdentity(disk)+".intent"); }
    private static String pathIdentity(File disk)throws IOException { return hash(disk.getCanonicalPath()); }
    private static String identity(File disk,long offset)throws IOException { return digest(disk,0,Math.min(offset,34L*512)); }
    private static String hash(String text)throws IOException {
        try { return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException error) { throw new IOException(error); }
    }
    public static String digest(File file,long offset,long length)throws IOException {
        try {
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            try(var input=new RandomAccessFile(file,"r")) {
                input.seek(offset);byte[] data=new byte[65536];
                while(length>0) {
                    int n=input.read(data,0,(int)Math.min(data.length,length));
                    if(n<0)throw new EOFException("Truncated region");sha.update(data,0,n);length-=n;
                }
            }
            return HexFormat.of().withUpperCase().formatHex(sha.digest());
        } catch(java.security.NoSuchAlgorithmException error) { throw new IOException(error); }
    }
    private static void copy(File source,long from,File target,long to,long length)throws IOException {
        try(var in=new RandomAccessFile(source,"r");var out=new RandomAccessFile(target,"rw")) {
            in.seek(from);out.seek(to);byte[] buffer=new byte[65536];
            while(length>0) {
                int n=in.read(buffer,0,(int)Math.min(buffer.length,length));
                if(n<0)throw new EOFException("Truncated update source");out.write(buffer,0,n);length-=n;
            }
            out.getFD().sync();
        }
    }
}
