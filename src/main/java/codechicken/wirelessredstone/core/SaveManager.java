package codechicken.wirelessredstone.core;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Iterator;
import java.util.Map.Entry;
import java.util.TreeMap;

import net.minecraft.world.World;

import com.google.common.io.Closer;

import codechicken.core.CommonUtils;
import codechicken.lib.config.ConfigFile;
import codechicken.lib.config.SimpleProperties;
import codechicken.lib.vec.BlockCoord;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

public class SaveManager {

    private static final byte[] EMPTY_MAP = new byte[RedstoneEther.numfreqs * Short.BYTES];

    private final File mapFile;
    private Closer files;
    private RandomAccessFile freqMapFile;
    private RandomAccessFile smallSectorFile;
    private RandomAccessFile largeSectorFile;
    private RandomAccessFile rwfile;

    protected static SimpleProperties freqProp;
    protected static SimpleProperties generalProp;
    private static final ConfigFile globalconfig;

    private static File activeMapFile;

    private ArrayList<Boolean> usedSmallSectors;
    private ArrayList<Boolean> usedLargeSectors;
    private int[] freqMapOffsets;

    private long lastcleanuptime;

    private final int dimension;

    /** Per frequency, a flattened [dimension, activetransmitters, ...] snapshot taken at save time. */
    private static int[][] freqDimensionHashes;

    private static boolean loadinginfo;

    private static final Int2ObjectOpenHashMap<SaveManager> dimensionManagers = new Int2ObjectOpenHashMap<>();

    private final int largesectorsize = 256;
    private final int smallsectorsize = 64;

    private final int largesectoroffset = 32767;

    static {
        Arrays.fill(EMPTY_MAP, (byte) -1);
        globalconfig = new ConfigFile(new File(CommonUtils.getMinecraftDir() + "/config", "WirelessRedstone.cfg"))
                .setComment(
                        "Wireless Redstone Chicken Bones Edition Configuration File:Deleting any element will restore it to it's default value:Block ID's will be automatically generated the first time it's run");
    }

    public static SaveManager getInstance(int dimension) {
        return dimensionManagers.get(dimension);
    }

    public static void reloadSave(World world) {
        SaveManager manager = new SaveManager(world);
        unloadSave(manager.dimension);
        dimensionManagers.put(manager.dimension, manager);
    }

    public static void unloadSave(int dimension) {
        SaveManager m = dimensionManagers.remove(dimension);
        if (m != null) m.unload();
    }

    public static void resetWorld() {
        if (!dimensionManagers.isEmpty()) return;
        freqDimensionHashes = null;

        File dir = new File(CommonUtils.getSaveLocation(0), "RedstoneEther");
        freqProp = properties(new File(dir, "fprop.dat"), true);
        generalProp = properties(new File(dir, "gprop.dat"), false);
        if (!Files.notExists(generalProp.propertyFile.toPath())) generalProp.load();
        activeMapFile = new File(dir, "dimMap.dat");
    }

    private static SimpleProperties properties(File file, boolean saveOnChange) {
        return new SimpleProperties(file, saveOnChange) {

            @Override
            public void save() {
                ensureDirectory(propertyFile.getParentFile());
                super.save();
            }
        };
    }

    private static void ensureDirectory(File dir) {
        if (dir.isDirectory()) return;
        try {
            Files.createDirectories(dir.toPath());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private SaveManager(World world) {
        dimension = CommonUtils.getDimension(world);
        File dir = new File(CommonUtils.getSaveLocation(world), "RedstoneEther");
        mapFile = new File(dir, "fmap.dat");
    }

    private void openFiles() throws IOException {
        File dir = mapFile.getParentFile();
        Closer opened = Closer.create();
        try {
            freqMapFile = opened.register(new RandomAccessFile(mapFile, "rw"));
            smallSectorFile = opened.register(new RandomAccessFile(new File(dir, "node1.dat"), "rw"));
            largeSectorFile = opened.register(new RandomAccessFile(new File(dir, "node2.dat"), "rw"));
            initSectors();
            files = opened;
        } finally {
            if (files == null) opened.close();
        }
    }

    private void initEmptyStorage() throws IOException {
        File dir = mapFile.getParentFile();
        ensureDirectory(dir);
        if (Files.notExists(mapFile.toPath())) {
            // Publish only a complete map, even if the first save is interrupted
            Path temp = Files.createTempFile(dir.toPath(), "fmap", ".tmp");
            try {
                Files.write(temp, EMPTY_MAP);
                Files.move(temp, mapFile.toPath(), StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
        openFiles();
        freqMapOffsets = new int[RedstoneEther.numfreqs];
        Arrays.fill(freqMapOffsets, -1);
        removeTrailingSectors();
    }

    private void setFreqSector(int freq, int sector) {
        try {
            freqMapFile.seek((freq - 1) * 2);
            freqMapFile.writeShort(sector);
            freqMapOffsets[freq - 1] = sector;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void seekSector(int sector) {
        try {
            if (sector >= largesectoroffset) {
                rwfile = largeSectorFile;
                sector -= largesectoroffset;
                rwfile.seek(sector * largesectorsize);
            } else {
                rwfile = smallSectorFile;
                rwfile.seek(sector * smallsectorsize);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void setSectorUsed(int sector, boolean used) {
        ArrayList<Boolean> usedsectors = (sector >= largesectoroffset) ? usedLargeSectors : usedSmallSectors;
        if (sector >= largesectoroffset) {
            sector -= largesectoroffset;
        }
        usedsectors.set(sector, used);
    }

    private int getNewSector(boolean large) {
        try {
            if (large) {
                RandomAccessFile file = largeSectorFile;

                long prevpos = file.getFilePointer();

                file.seek(file.length());
                file.writeShort(-1); // the next sector is not set
                file.write(new byte[largesectorsize - 2]); // fill the rest of this sector with 0's
                file.seek(prevpos);

                usedLargeSectors.add(false);

                return ((int) file.length() / largesectorsize) - 1 + largesectoroffset;
            }

            RandomAccessFile file = smallSectorFile;

            long prevpos = file.getFilePointer();

            file.seek(file.length());
            file.writeShort(-1); // the next sector is not set
            file.write(new byte[smallsectorsize - 2]); // fill the rest of this sector with 0's
            file.seek(prevpos);

            usedSmallSectors.add(false);

            return ((int) file.length() / smallsectorsize) - 1;

        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private int getUnusedSector(int numnodes) {
        final int maxsmallnodes = 5;
        final boolean largesector = (numnodes > maxsmallnodes);
        ArrayList<Boolean> usedsectors = largesector ? usedLargeSectors : usedSmallSectors;

        for (int i = 0; i < usedsectors.size(); i++)
            if (!usedsectors.get(i)) return i + (largesector ? largesectoroffset : 0);

        return getNewSector(numnodes > maxsmallnodes);
    }

    private void setNextSector(int sector, int nextsector) {
        seekSector(sector);
        try {
            rwfile.writeShort((short) nextsector);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void setSectorLength(int sector, int numnodes) {
        seekSector(sector);
        try {
            rwfile.skipBytes(2);
            rwfile.writeShort((short) numnodes);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private int getNextSector(int sector) {
        seekSector(sector);
        try {
            int nextsector = rwfile.readShort() & 0xFFFF;
            if (nextsector == 0xFFFF) // empty handling
            {
                nextsector = -1;
            }
            return nextsector;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private int getSectorLength(int sector) {
        seekSector(sector);
        try {
            rwfile.skipBytes(2);
            return rwfile.readShort() & 0xFFFF;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void markSectorStackUnused(int firstsector) {
        int nextsector = firstsector;
        while (true) // sector unused setting loop
        {
            if (nextsector == -1) {
                break;
            }
            int sector = nextsector;
            setSectorUsed(sector, false);
            setNextSector(sector, -1);
            nextsector = getNextSector(nextsector);
        }
    }

    private void writeNodes(int freq, ArrayList<BlockCoord> nodes) {
        try {
            int numnodes = nodes.size();
            int nextsector = freqMapOffsets[freq - 1];
            if (nextsector == -1) {
                nextsector = getUnusedSector(numnodes);
                setFreqSector(freq, nextsector);
            } else {
                markSectorStackUnused(nextsector);
            }
            setSectorUsed(nextsector, true);
            int thissector;

            int writtennodes;
            boolean largesector;
            int nodespersector;

            final int largesectornodes = largesectorsize / 12;
            final int smallsectornodes = smallsectorsize / 12;

            while (true) // sector following / creation loop
            {
                seekSector(nextsector);
                rwfile.skipBytes(4); // skip the header info

                thissector = nextsector;
                writtennodes = 0;
                largesector = nextsector >= largesectoroffset;
                nodespersector = largesector ? largesectornodes : smallsectornodes;

                while (writtennodes != nodespersector && numnodes > 0) // sector node writing loop
                {
                    BlockCoord node = nodes.get(nodes.size() - numnodes);

                    rwfile.writeInt(node.x);
                    rwfile.writeInt(node.y);
                    rwfile.writeInt(node.z);

                    numnodes--;
                    writtennodes++;
                }

                setSectorLength(thissector, writtennodes);

                if (numnodes == 0) // finished
                {
                    setNextSector(thissector, -1);
                    break;
                }

                nextsector = getUnusedSector(numnodes);
                setSectorUsed(nextsector, true);
                setNextSector(thissector, nextsector);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void saveFreq(int freq, int activetransmitters, TreeMap<BlockCoord, Boolean> transmittermap,
            Int2IntMap dimensionHash) {
        try {
            ArrayList<BlockCoord> nodes = new ArrayList<>(activetransmitters);
            for (Entry<BlockCoord, Boolean> entry : transmittermap.entrySet()) {
                if (nodes.size() == activetransmitters) break;
                if (entry.getValue()) nodes.add(entry.getKey());
            }

            if (nodes.isEmpty()) {
                if (freqMapOffsets != null) setFreqSector(freq, -1);
            } else {
                if (freqMapOffsets == null) initEmptyStorage();
                writeNodes(freq, nodes);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        // Another dimension can flush these counts, so snapshot them only after the local save succeeds
        int[] flattened = new int[dimensionHash.size() * 2];
        int i = 0;
        for (Int2IntMap.Entry entry : dimensionHash.int2IntEntrySet()) {
            flattened[i++] = entry.getIntKey();
            flattened[i++] = entry.getIntValue();
        }
        if (freqDimensionHashes == null) freqDimensionHashes = new int[RedstoneEther.numfreqs + 1][];
        freqDimensionHashes[freq] = flattened;
    }

    private byte[] loadFreqMap() throws IOException {
        if (Files.notExists(mapFile.toPath())) return null;

        byte[] offsets = new byte[EMPTY_MAP.length];
        try (RandomAccessFile input = new RandomAccessFile(mapFile, "r")) {
            input.readFully(offsets);
        }
        if (Arrays.equals(offsets, EMPTY_MAP)) return null;

        openFiles();
        return offsets;
    }

    private void initSectors() {
        int numsmallsectors;
        int numlargesectors;
        try {
            numsmallsectors = (int) (smallSectorFile.length() / smallsectorsize);
            numlargesectors = (int) (largeSectorFile.length() / largesectorsize);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        usedSmallSectors = new ArrayList<>(numsmallsectors);
        for (int i = 0; i < numsmallsectors; i++) // intialize array
        {
            usedSmallSectors.add(false);
        }

        usedLargeSectors = new ArrayList<>(numlargesectors);
        for (int i = 0; i < numlargesectors; i++) // intialize array
        {
            usedLargeSectors.add(false);
        }
    }

    private void loadNodes(byte[] offsets) {
        // Reset counts restored from dimMap.dat or retained on unload before recounting saved nodes
        BitSet frequencies = RedstoneEther.server().takeActiveFrequencies(dimension);
        if (offsets != null) {
            if (frequencies == null) frequencies = new BitSet();
            ByteBuffer map = ByteBuffer.wrap(offsets);
            freqMapOffsets = new int[RedstoneEther.numfreqs];
            for (int i = 0; i < freqMapOffsets.length; i++) {
                int sector = map.getChar();
                freqMapOffsets[i] = sector == 0xffff ? -1 : sector;
                if (sector != 0xffff) frequencies.set(i + 1);
            }
        }
        if (frequencies == null) return;
        for (int freq = frequencies.nextSetBit(1); freq >= 0; freq = frequencies.nextSetBit(freq + 1)) {
            RedstoneEther.server().setDimensionTransmitterCount(freq, dimension, 0);
            if (freqMapOffsets == null) continue;
            int nextsector = freqMapOffsets[freq - 1];
            if (nextsector == -1) continue;

            while (true) {
                seekSector(nextsector);
                setSectorUsed(nextsector, true);

                int numnodes = getSectorLength(nextsector);

                for (int j = 0; j < numnodes; j++) {
                    try {
                        RedstoneEther.server()
                                .loadTransmitter(dimension, rwfile.readInt(), rwfile.readInt(), rwfile.readInt(), freq);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }

                nextsector = getNextSector(nextsector);
                if (nextsector == -1) // end of list
                {
                    break;
                }
            }

            RedstoneEther.server().setFreqClean(freq, dimension);
        }
    }

    public void removeTrailingSectors() {
        if (files == null) return;
        try {
            final int cleanuptimeneeded = 300 * 1000; // 5 min
            if (lastcleanuptime != 0 && System.currentTimeMillis() - lastcleanuptime < cleanuptimeneeded) // 0 means
                                                                                                          // loading
            {
                return;
            }
            int lastusedsector = -1;

            for (int i = 0; i < usedLargeSectors.size(); i++) // find the last used sector
            {
                if (usedLargeSectors.get(i)) {
                    lastusedsector = i;
                }
            }
            for (int i = usedLargeSectors.size() - 1; i > lastusedsector; i--) // remove sectors from list
            {
                usedLargeSectors.remove(i);
            }
            largeSectorFile.setLength((lastusedsector + 1) * largesectorsize); // truncate the file

            lastusedsector = -1;
            for (int i = 0; i < usedSmallSectors.size(); i++) {
                if (usedSmallSectors.get(i)) {
                    lastusedsector = i;
                }
            }

            for (int i = usedSmallSectors.size() - 1; i > lastusedsector; i--) {
                usedSmallSectors.remove(i);
            }
            smallSectorFile.setLength((lastusedsector + 1) * smallsectorsize);

            lastcleanuptime = System.currentTimeMillis();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void loadEther() {
        try {
            loadNodes(loadFreqMap());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        lastcleanuptime = 0;
        removeTrailingSectors();
    }

    public static void loadFreqInfo() {
        if (Files.notExists(freqProp.propertyFile.toPath())) return;
        freqProp.load();
        int originalSize = freqProp.propertyMap.size();
        loadinginfo = true;
        for (Iterator<Entry<String, String>> iterator = freqProp.propertyMap.entrySet().iterator(); iterator
                .hasNext();) {
            Entry<String, String> entry = iterator.next();
            boolean success = false;
            try {
                int freq;
                {
                    Integer val = Integer.parseInt(entry.getKey().substring(0, entry.getKey().indexOf('.')));
                    if (val == null) continue;
                    freq = val;
                }

                if (entry.getKey().endsWith(".colour") || entry.getKey().endsWith(".c")) {
                    int colourindex;
                    {
                        Integer val = Integer.parseInt(entry.getValue());
                        if (val == null) continue;
                        colourindex = val;
                    }

                    RedstoneEther.server().setFreqColour(freq, colourindex);
                    success = true;
                } else if (entry.getKey().endsWith(".name") || entry.getKey().endsWith(".n")) {
                    RedstoneEther.server().setFreqName(freq, entry.getValue());
                    success = true;
                } else if (entry.getKey().endsWith(".owner")) {
                    RedstoneEther.server().setFreqOwner(freq, entry.getValue());
                    success = true;
                }
            } catch (Exception e) {} finally {
                if (!success) iterator.remove();
            }
        }
        loadinginfo = false;
        if (freqProp.propertyMap.size() != originalSize) freqProp.save();
    }

    public static void loadDimensionHash() {
        if (activeMapFile.length() == 0) return;

        DataInputStream din;
        try {
            din = new DataInputStream(new FileInputStream(activeMapFile));

            try {
                while (true)
                    RedstoneEther.server().setDimensionTransmitterCount(din.readShort(), din.readInt(), din.readInt());
            } catch (EOFException eof) {} finally {
                din.close();
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static void saveDimensionHash() {
        if (freqDimensionHashes == null) return;
        ensureDirectory(activeMapFile.getParentFile());

        try {
            DataOutputStream dout = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(activeMapFile)));

            for (int freq = 1; freq <= RedstoneEther.numfreqs; freq++) {
                int[] flattened = freqDimensionHashes[freq];
                if (flattened == null) continue;

                for (int i = 0; i < flattened.length; i += 2) {
                    if (flattened[i + 1] > 0) {
                        dout.writeShort(freq);
                        dout.writeInt(flattened[i]);
                        dout.writeInt(flattened[i + 1]);
                    }
                }
            }

            dout.close();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static ConfigFile config() {
        return globalconfig;
    }

    public static boolean isLoading() {
        return loadinginfo;
    }

    public static void unloadAll() {
        for (SaveManager manager : dimensionManagers.values()) {
            manager.unload();
        }
        dimensionManagers.clear();
    }

    private void unload() {
        if (files == null) return;
        try {
            files.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
