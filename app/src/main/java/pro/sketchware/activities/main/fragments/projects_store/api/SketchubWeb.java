package pro.sketchware.activities.main.fragments.projects_store.api;

import android.text.Html;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sketchware Arena: the projects store without a Sketchub API key. The API (sketchub.in/api/v3) only answers with the
 * private key of the official builds, so the store reads the public website (web.sketchub.in) instead: the sections
 * of its home page and the details of a project page. Blocking calls: use a background thread.
 */
public final class SketchubWeb {

    public static final String BASE = "https://web.sketchub.in";
    public static final String SECTION_RECENT = "New & Updated";
    public static final String SECTION_EDITORS_CHOICE = "Editor's choice";
    public static final String SECTION_TRENDING = "Trending";
    public static final String SECTION_MOST_LIKED = "Most Liked";

    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    private static final Pattern SECTION = Pattern.compile("content__subheader\">\\s*<p class=\"text text-s1\">([^<]*)</p>");
    private static final Pattern CARD = Pattern.compile("<a class=\"appCard\" href=\"/p/(\\d+)\">(.*?)</a>", Pattern.DOTALL);
    private static final Pattern IMG = Pattern.compile("<img[^>]*src=\"([^\"]+)\"");
    private static final Pattern CARD_NAME = Pattern.compile("appCard__appname[^>]*>(.*?)</p>", Pattern.DOTALL);
    private static final Pattern CARD_NUMBERS = Pattern.compile("<p class=\"text text-b3\">([^<]*)</p>");

    private SketchubWeb() {
    }

    /** The sections of the home page (New &amp; Updated, Editor's choice, Trending, Most Liked), in page order. */
    public static Map<String, List<ProjectModel.Project>> home() throws IOException {
        String html = get(BASE + "/");
        Map<String, List<ProjectModel.Project>> sections = new LinkedHashMap<>();
        Matcher section = SECTION.matcher(html);
        List<int[]> bounds = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (section.find()) {
            names.add(text(section.group(1)));
            bounds.add(new int[]{section.end(), html.length()});
        }
        for (int i = 0; i < bounds.size(); i++) {
            if (i + 1 < bounds.size()) bounds.get(i)[1] = bounds.get(i + 1)[0];
            sections.put(names.get(i), cards(html.substring(bounds.get(i)[0], bounds.get(i)[1])));
        }
        if (sections.isEmpty()) {
            List<ProjectModel.Project> all = cards(html);
            if (all.isEmpty()) throw new IOException("Sketchub's website has no projects right now");
            sections.put(SECTION_RECENT, all);
        }
        return sections;
    }

    /** The website's search (web.sketchub.in/search?q=): its first 20 results. */
    public static List<ProjectModel.Project> search(String query) throws IOException {
        return cards(get(BASE + "/search?q=" + java.net.URLEncoder.encode(query.trim(), "UTF-8")));
    }

    private static List<ProjectModel.Project> cards(String html) {
        List<ProjectModel.Project> projects = new ArrayList<>();
        Matcher card = CARD.matcher(html);
        while (card.find()) {
            String body = card.group(2);
            ProjectModel.Project project = empty(card.group(1));
            Matcher img = IMG.matcher(body);
            if (img.find()) project.setIcon(img.group(1));
            Matcher name = CARD_NAME.matcher(body);
            if (name.find()) project.setTitle(text(name.group(1)));
            Matcher numbers = CARD_NUMBERS.matcher(body);
            if (numbers.find()) project.setLikes(text(numbers.group(1)));
            if (numbers.find()) project.setComments(text(numbers.group(1)));
            projects.add(project);
        }
        return projects;
    }

    /** A project with every field set, so the store screens never see null. */
    public static ProjectModel.Project empty(String id) {
        ProjectModel.Project project = new ProjectModel.Project();
        project.setId(id);
        project.setTitle("");
        project.setDescription("");
        project.setWhatsnew("");
        project.setCategory("");
        project.setProjectType("");
        project.setDemoLink("");
        project.setVideoUrl("");
        project.setIcon("");
        project.setScreenshot1("");
        project.setScreenshot2("");
        project.setScreenshot3("");
        project.setScreenshot4("");
        project.setScreenshot5("");
        project.setProjectSize("");
        project.setLikes("0");
        project.setComments("0");
        project.setDownloads("");
        project.setUid("");
        project.setTimestamp("");
        project.setPublishedTimestamp("");
        project.setIsVerified("0");
        project.setIsEditorChoice("0");
        project.setUserName("");
        project.setUserProfilePic("");
        return project;
    }

    /** Fills the details of {@code project} from its page (web.sketchub.in/p/&lt;id&gt;). */
    public static void details(ProjectModel.Project project) throws IOException {
        String html = get(BASE + "/p/" + project.getId());
        String title = first(html, "project__name[^>]*>(.*?)</h2>");
        if (title != null) project.setTitle(text(title));
        String author = first(html, "project__author[^>]*>(.*?)</a>");
        if (author != null) project.setUserName(text(author));
        Matcher chips = Pattern.compile("<button class=\"sk-chips[^>]*>(.*?)</button>", Pattern.DOTALL).matcher(html);
        if (chips.find()) project.setCategory(text(chips.group(1)));
        if (chips.find()) project.setProjectType(text(chips.group(1)));
        String size = first(html, "id=\"download_button\"[^>]*>[^(<]*\\(([^)<]*)\\)");
        if (size != null) project.setProjectSize(text(size));
        Matcher stats = Pattern.compile("lcd-stats__item\">.*?<span>([^<]*)</span>", Pattern.DOTALL).matcher(html);
        while (stats.find()) {
            String stat = text(stats.group(1));
            String number = stat.replaceAll("[^0-9.,kKmM]", "");
            String lower = stat.toLowerCase();
            if (lower.contains("like")) project.setLikes(number);
            else if (lower.contains("comment")) project.setComments(number);
            else if (lower.contains("download")) project.setDownloads(number);
        }
        String whatsNew = first(html, "project-whatsnew__heading[^>]*>.*?</h2>(.*?)</div>");
        if (whatsNew != null) project.setWhatsnew(text(whatsNew));
        String about = first(html, "project-about\">.*?</h2>(.*?)</div>");
        if (about != null) project.setDescription(text(about));
        String screenshots = first(html, "class=\"project-screenshot\">(.*?)</div>");
        if (screenshots != null) {
            Matcher img = IMG.matcher(screenshots);
            List<String> urls = new ArrayList<>();
            while (img.find() && urls.size() < 5) urls.add(img.group(1));
            if (urls.size() > 0) project.setScreenshot1(urls.get(0));
            if (urls.size() > 1) project.setScreenshot2(urls.get(1));
            if (urls.size() > 2) project.setScreenshot3(urls.get(2));
            if (urls.size() > 3) project.setScreenshot4(urls.get(3));
            if (urls.size() > 4) project.setScreenshot5(urls.get(4));
        }
        String icon = first(html, "<div class=\"project\">\\s*<img[^>]*src=\"([^\"]+)\"");
        if (icon != null) project.setIcon(icon);
    }

    private static String first(String html, String regex) {
        Matcher matcher = Pattern.compile(regex, Pattern.DOTALL).matcher(html);
        return matcher.find() ? matcher.group(1) : null;
    }

    /** HTML to plain text (paragraphs and line breaks kept). */
    private static String text(String html) {
        String withBreaks = html.replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("(?i)</p>\\s*<p[^>]*>", "\n\n");
        String plain = Html.fromHtml(withBreaks, Html.FROM_HTML_MODE_LEGACY).toString();
        return plain.replace('\u00a0', ' ').replaceAll("\n{3,}", "\n\n").trim();
    }

    public static String userAgent() {
        return USER_AGENT;
    }

    static String get(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setRequestProperty("Accept", "text/html");
        try {
            int code = connection.getResponseCode();
            if (code >= 400) throw new IOException("Sketchub: HTTP " + code);
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                return out.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }
}
