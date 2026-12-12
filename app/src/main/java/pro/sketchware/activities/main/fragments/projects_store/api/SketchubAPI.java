package pro.sketchware.activities.main.fragments.projects_store.api;

import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

import pro.sketchware.utility.Network;

public class SketchubAPI {

    private static final String TAG = "SketchubAPI";
    private static final String BASE_URL = "https://sketchub.in/api/v3/";
    private static final String GET_PROJECTS_ENDPOINT = "get_project_list";

    private final String apiKey;
    private final Network network = new Network();
    private final Gson gson = new Gson();

    public SketchubAPI(String apiKey) {
        this.apiKey = apiKey;
    }

    /** Whether a key was set at build time (SKETCHUB_API_KEY); without it the API answers "Invalid API key". */
    public boolean hasKey() {
        return apiKey != null && !apiKey.trim().isEmpty() && !"null".equals(apiKey.trim());
    }

    public void getEditorsChoicerProjects(int pageNumber, Consumer<ProjectModel> consumer) {
        getProjects("editor_choice", pageNumber, consumer);
    }

    public void getMostDownloadedProjects(int pageNumber, Consumer<ProjectModel> consumer) {
        getProjects("most_downloaded", pageNumber, consumer);
    }

    public void getRecentProjects(int pageNumber, Consumer<ProjectModel> consumer) {
        getProjects(null, pageNumber, consumer);
    }

    /**
     * Sketchware Arena: searches the public projects (title and description), optionally only of a category
     * (its name, e.g. "Tools") and / or a project type ("sketchware_pro", "sketchware_project",
     * "android_studio_project", "sh_recovery"). 20 projects a page, {@link ProjectModel#getTotalPages()} pages.
     * The consumer gets null when the request failed, an empty list when nothing was found.
     */
    public void searchProjects(String keywords, String category, String projectType, int pageNumber, Consumer<ProjectModel> consumer) {
        Map<String, String> formData = new HashMap<>();
        if (keywords != null && !keywords.trim().isEmpty()) formData.put("search_keywords", keywords.trim());
        if (category != null && !category.isEmpty()) formData.put("category", category);
        if (projectType != null && !projectType.isEmpty()) formData.put("project_type", projectType);
        request(formData, pageNumber, consumer, true);
    }

    /** The categories: {name, number of projects} pairs (null if the request failed). */
    public void getCategories(Consumer<java.util.List<String[]>> consumer) {
        Map<String, String> formData = new HashMap<>();
        formData.put("api_key", apiKey);
        network.postForm(BASE_URL + "get_categories", null, formData, response -> {
            java.util.List<String[]> result = null;
            try {
                org.json.JSONArray array = new org.json.JSONObject(response).getJSONArray("categories");
                result = new java.util.ArrayList<>();
                for (int i = 0; i < array.length(); i++) {
                    org.json.JSONObject o = array.getJSONObject(i);
                    result.add(new String[]{o.optString("category_name"), o.optString("total_projects")});
                }
            } catch (Exception e) {
                Log.w(TAG, "Categories", e);
            }
            consumer.accept(result);
        });
    }

    private void getProjects(String scope, int pageNumber, Consumer<ProjectModel> consumer) {
        Map<String, String> formData = new HashMap<>();
        if (scope != null) formData.put("scope", scope);
        request(formData, pageNumber, consumer, false);
    }

    private void request(Map<String, String> formData, int pageNumber, Consumer<ProjectModel> consumer, boolean emptyIsResult) {
        formData.put("api_key", apiKey);
        formData.put("page_number", String.valueOf(pageNumber));

        network.postForm(BASE_URL + GET_PROJECTS_ENDPOINT, null, formData, response -> {
            if (response != null && !response.isEmpty()) {
                try {
                    ProjectModel projectModel = gson.fromJson(response, ProjectModel.class);
                    if (emptyIsResult && projectModel != null && projectModel.getProjects() == null
                            && "success".equals(new org.json.JSONObject(response).optString("status"))) {
                        projectModel.setProjects(new java.util.ArrayList<>());
                    }
                    consumer.accept(projectModel == null || projectModel.getProjects() == null ? null : projectModel);
                } catch (JsonSyntaxException | org.json.JSONException e) {
                    Log.e(TAG, "Failed to parse response", e);
                    consumer.accept(null);
                }
            } else {
                consumer.accept(null);
            }
        });
    }
}
