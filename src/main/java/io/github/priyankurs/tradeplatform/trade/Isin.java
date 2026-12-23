package io.github.priyankurs.tradeplatform.trade;

/** ISO 6166 ISIN validation including the Luhn check digit (letters expand to two digits, A=10 … Z=35). */
public final class Isin {

    private Isin() {
    }

    public static boolean isValid(String isin) {
        if (isin == null || !isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")) {
            return false;
        }
        StringBuilder digits = new StringBuilder();
        for (char c : isin.substring(0, 11).toCharArray()) {
            digits.append(Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10));
        }
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(digits.length() - 1 - i) - '0';
            if (i % 2 == 0) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
        }
        int check = (10 - sum % 10) % 10;
        return check == isin.charAt(11) - '0';
    }
}
