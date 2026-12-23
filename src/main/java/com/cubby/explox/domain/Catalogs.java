package com.cubby.explox.domain;

import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everything for sale and the shared world, read from resources/catalog. Nothing here has a random prize. */
public record Catalogs(Explox explox, Map<String, ExworldProduct> exworld, Merch merch, World world,
                       Trade trade) {

    /** What every price in here is in. */
    public static final String MONEY = "usd";

    public record Product(long cents, String name, long sip, long elite, int discountPct, List<String> items) {}

    public record Rental(long cents, String name, String vehicle) {}

    public record Explox(Map<String, Product> oneTime, Map<String, Rental> rentals) {}

    public record ExworldProduct(String name, long cents, String kind, long amount) {
        public boolean subscription() {
            return kind.equals("pass") || kind.equals("member");
        }
    }

    /**
     * @param id        what newer games call it; the key is its name in the older ones
     * @param health    the first time; it grows with every defeat
     * @param backAfter seconds between its defeat and its return
     */
    public record Boss(String id, int health, long backAfter) {}

    /**
     * @param gate      damage the gate takes before anybody gets in
     * @param needed    defenders to beat
     * @param backAfter seconds until the fort is taken back and can be fought for again
     */
    public record Fort(String name, int gate, int needed, long backAfter) {}

    /** @param price what it costs in S.I.P. while nobody owns it */
    public record Lot(String name, long price) {}

    /** The shared world. Territories have only the kills they take. Lots are the ones players may buy and sell. */
    public record World(Map<String, Boss> bosses, Map<String, Integer> territories, Map<String, Fort> forts,
                        Map<String, Lot> lots) {}

    /** Another version of every food, dearer or cheaper by {@code times}. */
    public record Style(String id, String name, double times) {}

    public record Food(String id, String name, long price) {}

    /** @param price what one costs the owner of a store, who buys a box of them */
    public record Good(String name, long price) {}

    /**
     * Stores that players run for other players.
     *
     * @param box       how many of a thing come in a box
     * @param shelfMost how many fit on a shelf
     * @param usual     a new shelf asks so many times what the owner paid
     * @param most      the most that may be asked, in times what the owner paid
     * @param atOnce    how many a customer may buy in one go
     * @param kinds     the kinds of store by id. The name is the only thing others read about a store
     */
    public record StoreRules(int box, int shelves, int shelfMost, long usual, long most, int atOnce,
                             Map<String, String> kinds, List<Food> foods, List<Style> styles) {
        /** Every food in every style. The game makes the same list the same way. */
        public Map<String, Good> goods() {
            Map<String, Good> all = new LinkedHashMap<>();
            for (Style s : styles) {
                for (Food f : foods) {
                    String name = s.name().isEmpty() ? f.name() : s.name() + " " + f.name();
                    all.put(f.id() + "_" + s.id(), new Good(name, Math.max(1, Math.round(f.price() * s.times()))));
                }
            }
            return all;
        }
    }

    /** @param fair the least pay for one piece */
    public record Task(String name, long fair) {}

    /**
     * Players working for players.
     *
     * @param atOnce    how many pieces can be handed in together
     * @param mostHired jobs one player may have given out, and {@code mostWork} jobs and offers one may have
     */
    public record JobRules(long mostPay, int mostPieces, int atOnce, int mostHired, int mostWork, int offerHours,
                           int workHours, Map<String, Task> tasks) {}

    /** What players sell to and do for each other. */
    public record Trade(StoreRules store, JobRules jobs) {}

    public record MerchItem(String label, long cents) {}

    public record MerchDesign(String id, String label, String type) {}

    public record Merch(Map<String, MerchItem> items, long letterCents, int maxLetters, long stickerAddonCents,
                        int tipMinDollars, int tipMaxDollars, long bonusSip, List<String> sizes,
                        List<String> countries, List<String> modes, List<MerchDesign> designs,
                        Map<String, String> backPrint) {
        /** Every design comes in each mode, in the order the shop lists them. */
        public Map<String, MerchDesign> variants() {
            Map<String, MerchDesign> all = new LinkedHashMap<>();
            for (String mode : modes) {
                for (MerchDesign d : designs) {
                    String id = d.id() + "_" + mode;
                    String label = d.label() + " (" + mode + ")" + backPrint.getOrDefault(d.id(), "");
                    all.put(id, new MerchDesign(id, label, d.type()));
                }
            }
            return all;
        }
    }

    public static Catalogs load() {
        return new Catalogs(read("explox", new TypeReference<>() {}), read("exworld", new TypeReference<>() {}),
                read("merch", new TypeReference<>() {}), read("world", new TypeReference<>() {}),
                read("trade", new TypeReference<>() {}));
    }

    private static <T> T read(String name, TypeReference<T> type) {
        try (InputStream in = Catalogs.class.getResourceAsStream("/catalog/" + name + ".json")) {
            return Json.MAPPER.readValue(in, type);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
