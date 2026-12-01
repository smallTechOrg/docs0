package com.tools0.source.figma;

import java.util.List;

/**
 * What an admin chose on the Sources page. Teams are entered by id (Figma cannot list a person's teams);
 * a team with {@code allProjects} includes every project it has now or later, otherwise only the chosen
 * projects of that team are included.
 */
public record FigmaSelection(List<Team> teams, List<Project> projects) {

    /** A team entered by id, with the name Figma returned for it. */
    public record Team(String id, String name, boolean allProjects) {}

    /** A project ticked on its own. */
    public record Project(String id, String name, String teamId) {}

    public static final FigmaSelection NONE = new FigmaSelection(List.of(), List.of());

    /** True when nothing would be indexed. */
    public boolean isEmpty() {
        return teams.stream().noneMatch(Team::allProjects)
                && projects.stream().noneMatch(p -> teams.stream().anyMatch(t -> t.id().equals(p.teamId())));
    }
}
