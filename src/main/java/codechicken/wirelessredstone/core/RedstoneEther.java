package codechicken.wirelessredstone.core;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import codechicken.core.CommonUtils;
import codechicken.core.ServerUtils;
import codechicken.lib.math.MathHelper;
import codechicken.lib.vec.BlockCoord;
import codechicken.lib.vec.Vector3;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;

public abstract class RedstoneEther {

    public static final int numfreqs = 5000;
    // spotless:off
    public static final int jammerrange = SaveManager.config().getTag("core.jammer.range").setComment("Range In Blocks").getIntValue(10);
    public static final int jammerrangePow2 = jammerrange * jammerrange;
    public static final int jammertimeout = SaveManager.config().getTag("core.jammer.timeout").setComment("Timeout In Seconds:Applies to both blocks and players").getIntValue(60) * 20;
    public static final int jammerrandom = jammertimeout / 3;
    public static final int jammerentitywait = SaveManager.config().getTag("core.jammer.entitydelay").getIntValue(5) * 20;
    public static final int jammerentityretry = SaveManager.config().getTag("core.jammer.entityretry").setComment("Jam an entity again after x seconds").getIntValue(10) * 20;
    public static final int jammerblockwait = SaveManager.config().getTag("core.jammer.blockdelay").setComment("Delay in seconds before jamming the first time").getIntValue(10) * 20;
    // spotless:on
    public static ItemStack[] coloursetters;

    public static final int numcolours = 14;
    public static final float minrps = 0.02F;
    public static final float maxrps = 2.98F;
    public static final double gradrps = maxrps / 5000D;

    public static final String[] localdyenames = { "red", "green", "brown", "blue", "purple", "cyan", "silver", "gray",
            "pink", "lime", "yellow", "lightBlue", "magenta", "orange" };

    public static final String[] fulldyenames = { "Red", "Green", "Brown", "Blue", "Purple", "Cyan", "Light Gray",
            "Gray", "Pink", "Lime", "Yellow", "Light Blue", "Magenta", "Orange" };

    public static final int[] colours = { 0xFFB3312C, 0xFF336600, 0xFF51301A, 0xFF253192, 0xFF7B2FBE, 0xFF287697,
            0xFF848484, 0xFF434343, 0xFFD88198, 0xFF41CD34, 0xFFDECF2A, 0xFF6689D3, 0xFFC354CD, 0xFFEB8844 };

    static {
        SaveManager.config().getTag("core.jammer").useBraces();
    }

    private static RedstoneEtherServer serverEther;
    private static RedstoneEtherClient clientEther;

    public final boolean remote;
    protected RedstoneEtherFrequency[] freqarray;
    protected Int2ObjectOpenHashMap<DimensionalEtherHash> ethers = new Int2ObjectOpenHashMap<>();

    // Transmitters keep powering receivers while their dimension is unloaded
    private final Int2ObjectMap<BitSet> activeFrequencies = new Int2ObjectOpenHashMap<>();

    protected int publicfrequencyend;
    protected int sharedfrequencyend;
    protected int numprivatefreqs;

    protected HashSet<WirelessReceivingDevice> receivingdevices = new HashSet<>();
    protected HashMap<String, boolean[]> playerJammedMap;
    protected Int2ObjectOpenHashMap<String> privateFreqs;
    protected Object2IntOpenHashMap<EntityLivingBase> jammedentities;

    protected RedstoneEther(boolean client) {
        remote = client;
    }

    public void init(World world) {
        freqarray = new RedstoneEtherFrequency[numfreqs + 1];
        jammedentities = new Object2IntOpenHashMap<>();
        playerJammedMap = new HashMap<>();
        privateFreqs = new Int2ObjectOpenHashMap<>();
    }

    protected RedstoneEtherFrequency getFreq(int freq) {
        // it appears freq==0 is not supposed to happen
        // however under certain circumstance some device will end up being freq==0
        // I don't quite have a good idea on how it ends up that way, so I will just
        // put freq==0 into use
        if (freq < 0 || numfreqs < freq) {
            throw new ArrayIndexOutOfBoundsException();
        }
        final RedstoneEtherFrequency[] arr = freqarray;
        if (arr[freq] != null) {
            return arr[freq];
        }
        arr[freq] = new RedstoneEtherFrequency(this, freq);
        return arr[freq];
    }

    protected boolean freqExists(int freq) {
        if (freq < 0 || numfreqs < freq) {
            return false;
        }
        return freqarray[freq] != null;
    }

    public static int pythagorasPow2(BlockCoord node1, BlockCoord node2) {
        return (node1.x - node2.x) * (node1.x - node2.x) + (node1.y - node2.y) * (node1.y - node2.y)
                + (node1.z - node2.z) * (node1.z - node2.z);
    }

    public static double pythagorasPow2(BlockCoord node, Vector3 point) {
        return (node.x - point.x) * (node.x - point.x) + (node.y - point.y) * (node.y - point.y)
                + (node.z - point.z) * (node.z - point.z);
    }

    public static void loadServerWorld(World world) {
        int dimension = CommonUtils.getDimension(world);
        if (serverEther == null) {
            serverEther = new RedstoneEtherServer();
            serverEther.init(world);
        }
        serverEther.addEther(world, dimension);
    }

    public static void unloadServerWorld(World world) {
        int dimension = CommonUtils.getDimension(world);
        if (serverEther != null) serverEther.remEther(world, dimension);
    }

    public static void loadClientEther(World world) {
        clientEther = new RedstoneEtherClient();
        clientEther.init(world);
        clientEther.addEther(world, CommonUtils.getDimension(world));
    }

    public static void unloadServer() {
        if (serverEther != null) {
            serverEther.unload();
            serverEther = null;
        }
    }

    public static void unloadClient() {
        clientEther = null;
    }

    public static RedstoneEther get(boolean remote) {
        return remote ? clientEther : serverEther;
    }

    @SideOnly(Side.CLIENT)
    public static RedstoneEtherClient client() {
        return clientEther;
    }

    public static RedstoneEtherServer server() {
        return serverEther;
    }

    public static void registerColourSetters(ItemStack[] colours) {
        if (coloursetters != null) throw new IllegalStateException("Colour Setters Already Set");

        if (colours.length != numcolours + 1)
            throw new IllegalStateException("Not " + (numcolours + 1) + " colours in setter!");

        coloursetters = colours;
    }

    public static ItemStack[] getColourSetters() {
        if (coloursetters == null) {
            coloursetters = new ItemStack[] { new ItemStack(Items.dye, 1, 1), new ItemStack(Items.dye, 1, 2),
                    new ItemStack(Items.dye, 1, 3), new ItemStack(Items.dye, 1, 4), new ItemStack(Items.dye, 1, 5),
                    new ItemStack(Items.dye, 1, 6), new ItemStack(Items.dye, 1, 7), new ItemStack(Items.dye, 1, 8),
                    new ItemStack(Items.dye, 1, 9), new ItemStack(Items.dye, 1, 10), new ItemStack(Items.dye, 1, 11),
                    new ItemStack(Items.dye, 1, 12), new ItemStack(Items.dye, 1, 13), new ItemStack(Items.dye, 1, 14),
                    new ItemStack(Items.redstone, 1) };
        }
        return coloursetters;
    }

    public static TileEntity getTile(World world, BlockCoord node) {
        return world.getTileEntity(node.x, node.y, node.z);
    }

    public static int[] parseFrequencyRange(String freqstring) {
        String[] splitstring = freqstring.split("-");
        if (splitstring.length == 1) {
            try {
                return (new int[] { Integer.parseInt(splitstring[0]), Integer.parseInt(splitstring[0]) });
            } catch (NumberFormatException numberformatexception) {
                return (new int[] { -1, -1 });
            }
        }
        if (splitstring.length == 2) {
            try {
                return (new int[] { Integer.parseInt(splitstring[0]), Integer.parseInt(splitstring[1]) });
            } catch (NumberFormatException numberformatexception1) {
                return (new int[] { -1, -1 });
            }
        }
        return (new int[] { -1, -1 });
    }

    public static int getRandomTimeout(Random rand) {
        return jammertimeout + rand.nextInt(jammerrandom * 2) - jammerrandom;
    }

    public static float getRotation(double renderTime, int freq) {
        if (freq == 0) {
            return 0;
        }

        float spinangle = (float) ((renderTime / 20F) * (gradrps * freq + minrps));
        return spinangle * 6.2832F;
    }

    public static double getSineWave(double renderTime, int speed) {
        return MathHelper.sin(renderTime * 0.017453 * speed);
    }

    void trackActiveFrequency(int dimension, int freq) {
        activeFrequencies.computeIfAbsent(dimension, key -> new BitSet()).set(freq);
    }

    BitSet takeActiveFrequencies(int dimension) {
        return activeFrequencies.remove(dimension);
    }

    protected void addEther(World world, int dimension) {
        ethers.put(dimension, new DimensionalEtherHash(world));
    }

    /**
     * @return the world of a loaded dimension, or null if that dimension isn't in the ether
     */
    World getWorld(int dimension) {
        DimensionalEtherHash dimensionalEther = ethers.get(dimension);
        return dimensionalEther == null ? null : dimensionalEther.world;
    }

    public void remEther(World world, int dimension) {
        ethers.remove(dimension);
        for (int freq = 1; freq <= numfreqs; freq++) {
            if (this.freqExists(freq)) {
                freqarray[freq].remEther(dimension);
            }
        }
    }

    public void loadTransmitter(int dimension, int x, int y, int z, int freq) {
        BlockCoord node = new BlockCoord(x, y, z);
        ethers.get(dimension).transmittingblocks.put(node, new TXNodeInfo(freq, true));
        getFreq(freq).loadTransmitter(node, dimension);
    }

    public boolean isFreqOn(int freq) {
        if (freqExists(freq)) {
            return freqarray[freq].isOn();
        }
        return false;
    }

    public boolean isPlayerJammed(EntityPlayer player) {
        if (player == null || jammedentities == null) {
            return false;
        }
        return jammedentities.containsKey(player) && jammedentities.getInt(player) > 0;
    }

    public abstract void jamEntity(EntityLivingBase entity, boolean jam);

    private boolean[] getJammedFreqs(String username) {
        username = username.toLowerCase();
        boolean[] jammedFreqs = playerJammedMap.get(username);
        if (jammedFreqs == null) {
            playerJammedMap.put(username, new boolean[numfreqs + 1]);
            loadJammedFrequencies(username);
            jammedFreqs = playerJammedMap.get(username);
        }
        return jammedFreqs;
    }

    protected void loadJammedFrequencies(String username) {}

    public boolean canBroadcastOnFrequency(EntityPlayer player, int freq) {
        return canBroadcastOnFrequency(player.getCommandSenderName(), freq);
    }

    public boolean canBroadcastOnFrequency(String username, int freq) {
        if (freq == 0) // dummy :)
            return true;

        if (freq > numfreqs || freq <= 0) {
            return false;
        }

        if (freq <= publicfrequencyend) {
            return true;
        } else if (username != null && getJammedFreqs(username)[freq - 1]) {
            return false;
        } else if (privateFreqs.containsKey(freq)) {
            return privateFreqs.get(freq).equalsIgnoreCase(username);
        } else {
            return true;
        }
    }

    public String getJammedFrequencies(String username) {
        int endfreq = publicfrequencyend;
        StringBuilder jammedfreqs = new StringBuilder();
        do {
            int[] jammedrange = getNextFrequencyRange(username, endfreq + 1, true);
            int startfreq = jammedrange[0];
            endfreq = jammedrange[1];
            if (startfreq == -1) break;
            if (jammedfreqs.length() != 0) jammedfreqs.append(',');
            if (startfreq == endfreq) jammedfreqs.append(startfreq);
            else {
                jammedfreqs.append(startfreq);
                jammedfreqs.append('-');
                jammedfreqs.append(endfreq);
            }
        } while (endfreq <= 5000);

        return jammedfreqs.toString();
    }

    public int[] getNextFrequencyRange(String username, int beginfreq, boolean jammed) {
        boolean[] jammedFreqs = getJammedFreqs(username);
        int currentfreq = beginfreq;
        int startfreq = -1;
        do {
            if (currentfreq > numfreqs) {
                if (startfreq != -1) return (new int[] { startfreq, numfreqs });
                return (new int[] { -1, -1 }); // -1, -1 is none
            }
            if (jammedFreqs[currentfreq - 1] == jammed) // jammed
            {
                if (startfreq == -1) // last freq was open
                    startfreq = currentfreq;
            } else // open
            {
                if (startfreq != -1) // last freq was jammed
                    return (new int[] { startfreq, currentfreq - 1 });
            }
            currentfreq++;
        } while (true);
    }

    public void setLastPublicFrequency(int freq) {
        publicfrequencyend = freq;
        if (!remote) {
            SaveManager.generalProp.setProperty("PublicFrequencies", freq);
            WRCoreSPH.sendPublicFrequencyTo(null, publicfrequencyend);
        }

        verifyPrivateFreqs();

        if (freq > sharedfrequencyend) {
            setLastSharedFrequency(freq);
        }
    }

    private void verifyPrivateFreqs() {
        for (IntIterator iterator = privateFreqs.keySet().intIterator(); iterator.hasNext();) {
            int freq = iterator.nextInt();

            if (freq <= publicfrequencyend || freq > sharedfrequencyend) {
                iterator.remove();

                if (!remote) WRCoreSPH.sendSetFreqOwner(freq, "");
            }
        }
    }

    public void setLastSharedFrequency(int freq) {
        int prevEnd = Math.max(sharedfrequencyend, publicfrequencyend);
        sharedfrequencyend = freq;
        if (!remote) {
            SaveManager.generalProp.setProperty("SharedFrequencies", freq);
            WRCoreSPH.sendSharedFrequencyTo(null, publicfrequencyend);
        }
        verifyPrivateFreqs();

        for (String username : playerJammedMap.keySet()) {
            if (getJammedFrequencies(username).equals("" + (prevEnd + 1) + "-" + numfreqs)) {
                setFrequencyRange(username, 1, numfreqs, false);
                setFrequencyRange(username, sharedfrequencyend + 1, numfreqs, true);
            }
        }
    }

    public void setNumPrivateFreqs(int num) {
        numprivatefreqs = num;
        if (!remote) {
            SaveManager.generalProp.setProperty("PrivateFrequencies", num);
        }
    }

    public int getLastPublicFrequency() {
        return publicfrequencyend;
    }

    public int getLastSharedFrequency() {
        return sharedfrequencyend;
    }

    public int getNumPrivateFreqs() {
        return numprivatefreqs;
    }

    public void setFrequencyRange(String username, int firstfreq, int lastfreq, boolean jam) {
        if (!remote) {
            EntityPlayer player = ServerUtils.getPlayer(username);
            if (player != null) WRCoreSPH.sendSetFrequencyRangeTo(player, firstfreq, lastfreq, jam);
        }

        if (lastfreq > numfreqs) lastfreq = numfreqs;

        boolean[] jammedFreqs = getJammedFreqs(username);
        for (int settingfreq = firstfreq; settingfreq <= lastfreq; settingfreq++) jammedFreqs[settingfreq - 1] = jam;
    }

    public int getFreqColour(int freq) {
        int id = getFreqColourId(freq);
        if (id == -1) return 0xFFFFFFFF;

        return colours[id];
    }

    public int getFreqColourId(int freq) {
        // sometimes render gets in before init on servers
        if (freq == 0 || freqarray == null || freqarray[freq] == null) {
            return -1;
        }
        return freqarray[freq].getColourId();
    }

    public String getFreqColourName(int freq, boolean local) {
        int id = getFreqColourId(freq);

        return local ? localdyenames[id] : fulldyenames[id];
    }

    public void setFreqColour(int freq, int colourid) {
        getFreq(freq).setColour(colourid);
    }

    public String getFreqName(int freq) {
        if (freq == 0) {
            return null;
        }
        if (this.freqExists(freq)) {
            return freqarray[freq].getName();
        }
        return "";
    }

    public void setFreqName(int freq, String name) {
        getFreq(freq).setName(name);
    }

    public ArrayList<String> getMatchingAllowedNames(EntityPlayer player, String match) {
        ArrayList<String> allnames = new ArrayList<>();

        for (int freq = 1; freq <= numfreqs; freq++) {
            if (!this.freqExists(freq)) continue;
            String name = freqarray[freq].getName();
            if (name == null || name.isEmpty()
                    || !canBroadcastOnFrequency(player, freq)
                    || name.length() < match.length()
                    || !name.substring(0, match.length()).equalsIgnoreCase(match)) {
                continue;
            }
            allnames.add(name);
        }

        return allnames;
    }

    public ArrayList<String> getAllowedNames(EntityPlayer player) {
        ArrayList<String> allnames = new ArrayList<>();

        for (int freq = 1; freq <= numfreqs; freq++) {
            if (!this.freqExists(freq)) continue;
            String name = freqarray[freq].getName();
            if (name == null || name.isEmpty() || !canBroadcastOnFrequency(player, freq)) {
                continue;
            }
            allnames.add(name);
        }

        return allnames;
    }

    public ArrayList<String> getAllNames() {
        ArrayList<String> allnames = new ArrayList<>();

        for (int freq = 1; freq <= numfreqs; freq++) {
            if (!this.freqExists(freq)) continue;
            String name = freqarray[freq].getName();
            if (name == null || name.isEmpty()) {
                continue;
            }
            allnames.add(name);
        }

        return allnames;
    }

    public int getFreqByName(String slotname) {
        for (int freq = 1; freq <= numfreqs; freq++) {
            if (!this.freqExists(freq)) continue;
            String name = freqarray[freq].getName();
            if (name != null && name.equals(slotname)) {
                return freq;
            }
        }
        return -1;
    }

    public ArrayList<Integer> getPrivateFrequencies(String username) {
        ArrayList<Integer> list = new ArrayList<>();
        for (Int2ObjectMap.Entry<String> entry : privateFreqs.int2ObjectEntrySet()) {
            if (entry.getValue().equalsIgnoreCase(username)) list.add(entry.getIntKey());
        }
        return list;
    }

    public boolean isFreqPrivate(int freq) {
        return privateFreqs.containsKey(freq);
    }

    public String getFreqOwner(int freq) {
        return privateFreqs.get(freq);
    }

    public void removeFreqOwner(int freq) {
        privateFreqs.remove(freq);

        if (!remote) {
            SaveManager.freqProp.removeProperty(freq + ".owner");
            WRCoreSPH.sendSetFreqOwner(freq, "");
        }
    }

    public void setFreqOwner(int freq, String username) {
        if (username == null || username.isEmpty()) {
            removeFreqOwner(freq);
        } else {
            privateFreqs.put(freq, username);
            if (!remote && getPrivateFrequencies(username).size() < numprivatefreqs) {
                privateFreqs.put(freq, username);

                if (!SaveManager.isLoading()) SaveManager.freqProp.setProperty(freq + ".owner", username);

                WRCoreSPH.sendSetFreqOwner(freq, username);
            }
        }
    }

    public abstract void setFreq(ITileWireless tile, int freq);

    public static class TXNodeInfo {

        public final int freq;
        public boolean on;

        public TXNodeInfo(int freq2, boolean b) {
            freq = freq2;
            on = b;
        }
    }

    public static class DimensionalEtherHash {

        final World world;

        final TreeMap<BlockCoord, TXNodeInfo> transmittingblocks = new TreeMap<>();
        final TreeMap<BlockCoord, Integer> recievingblocks = new TreeMap<>();
        final HashSet<WirelessTransmittingDevice> transmittingdevices = new HashSet<>();
        final ArrayList<RedstoneEtherFrequency> freqsToSave = new ArrayList<>();

        final TreeSet<BlockCoord> jammerset = new TreeSet<>();
        final TreeMap<BlockCoord, Integer> jammednodes = new TreeMap<>();

        public DimensionalEtherHash(World world) {
            this.world = world;
        }
    }
}
