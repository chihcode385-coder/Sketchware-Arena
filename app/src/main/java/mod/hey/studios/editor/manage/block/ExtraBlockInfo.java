package mod.hey.studios.editor.manage.block;

public class ExtraBlockInfo {

    public transient boolean isMissing;
    private String code = "";
    private int color = 0;
    private String name = "";
    private int paletteColor = 0;
    private String spec = "";
    private String spec2 = "";
    /** Sketchware Arena: language of the code (java, kotlin or dart), null for old blocks (Java). */
    private String language;

    public String getName() {
        return name;
    }

    public void setName(String str) {
        name = str;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String str) {
        code = str;
    }

    public int getColor() {
        return color;
    }

    public void setColor(int i) {
        color = i;
    }

    public int getPaletteColor() {
        return paletteColor;
    }

    public void setPaletteColor(int i) {
        paletteColor = i;
    }

    public String getSpec() {
        return spec;
    }

    public void setSpec(String str) {
        spec = str;
    }

    public String getSpec2() {
        return spec2;
    }

    public void setSpec2(String str) {
        spec2 = str;
    }

    /** Sketchware Arena: the block's code in other languages (language → code), see BlockLanguages.forProject */
    private java.util.Map<String, String> translations;

    public void setTranslations(java.util.Map<String, String> translations) {
        this.translations = translations == null || translations.isEmpty() ? null : translations;
    }

    /** The saved translation of the code into {@code language}, or null. */
    public String getTranslatedCode(String language) {
        return translations == null ? null : translations.get(language);
    }

    /**
     * The code a project of {@code projectLanguage} uses: the block's own code if it is in that language, otherwise its
     * saved translation, otherwise the own code.
     */
    public String codeFor(String projectLanguage) {
        if (projectLanguage.equals(getLanguage())) return getCode();
        String translated = getTranslatedCode(projectLanguage);
        return translated != null && !translated.trim().isEmpty() ? translated : getCode();
    }

    public String getLanguage() {
        return language == null ? "java" : language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }
}
