package dev.friendai.architecture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

class ModelNoticeVoiceTest {
    private static final Pattern FIRST_PERSON = Pattern.compile("\\b(?:I|(?i:my|me|myself|is mine|was mine))\\b");
    private static final Set<String> NOTICE_METHODS =
            Set.of("notice", "routineNotice", "recoveryNotice", "postWorldNotice");
    private static final Set<String> NOTICE_TYPES = Set.of(
            "WorldNotice",
            "RoutineNotice",
            "BlockerNotice",
            "TaskFinished",
            "TaskCancelled",
            "PlanFinished",
            "PlanBlocked",
            "Replan",
            "SkillOutcome",
            "LocalOutcome",
            "SocialOpening");
    private static final Set<String> TEXT_PRODUCERS = Set.of(
            "BrainEvent.java",
            "HungerWatcher.java",
            "CombatController.java",
            "HappeningFeed.java",
            "SocialDirector.java",
            "SocialTopics.java",
            "OwnerFocus.java",
            "Threat.java",
            "MineReport.java",
            "PlacementRefusal.java",
            "ClearSkip.java",
            "MiningRefusal.java",
            "FireText.java",
            "FirePlanner.java",
            "ContainerTransfer.java",
            "ContainerTakeRun.java",
            "Scaffold.java",
            "QueueDriver.java",
            "QueuePolicy.java",
            "QueueSave.java",
            "QueueText.java",
            "TaskPersistenceCoordinator.java",
            "ExecutionCoordinator.java",
            "EscortPolicy.java",
            "PerceptionSnapshot.java",
            "OwnerFocusBuilder.java",
            "LiveGameContext.java");

    @Test
    void authoredModelNoticesDoNotSpeakInTheFirstPerson() throws IOException {
        List<Path> sources = new ArrayList<>();
        for (Path root :
                List.of(Path.of("src/main/java"), Path.of("src/client/java"), Path.of("engine/src/main/java"))) {
            try (var paths = Files.walk(root)) {
                paths.filter(path -> path.toString().endsWith(".java")).forEach(sources::add);
            }
        }

        List<String> violations = new ArrayList<>();
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var files = compiler.getStandardFileManager(null, null, null)) {
            var task = (JavacTask) compiler.getTask(
                    null, files, null, List.of("-proc:none"), null, files.getJavaFileObjectsFromPaths(sources));
            var positions = Trees.instance(task).getSourcePositions();
            for (var unit : task.parse()) {
                Path path = Path.of(unit.getSourceFile().toUri());
                var literals = new TreeScanner<Void, Void>() {
                    @Override
                    public Void visitLiteral(LiteralTree literal, Void unused) {
                        if (literal.getValue() instanceof String text
                                && FIRST_PERSON.matcher(text).find()
                                // The threat adapter uses this internal target token, then renders it in second person.
                                && !(path.getFileName().toString().equals("Threat.java") && text.equals("me"))) {
                            long line = unit.getLineMap().getLineNumber(positions.getStartPosition(unit, literal));
                            violations.add(path + ":" + line + ": " + text.strip());
                        }
                        return null;
                    }
                };
                if (TEXT_PRODUCERS.contains(path.getFileName().toString())
                        || path.toString().contains("/minecraft/task/")) {
                    literals.scan(unit, null);
                    continue;
                }
                // Inspect authored literals only. Values such as quoted player chat or a remembered claim stay data.
                new TreeScanner<Void, Void>() {
                    @Override
                    public Void visitMethodInvocation(MethodInvocationTree invocation, Void unused) {
                        if (NOTICE_METHODS.contains(
                                simpleName(invocation.getMethodSelect().toString()))) {
                            literals.scan(invocation.getArguments(), null);
                        }
                        return super.visitMethodInvocation(invocation, unused);
                    }

                    @Override
                    public Void visitNewClass(NewClassTree constructor, Void unused) {
                        if (NOTICE_TYPES.contains(
                                simpleName(constructor.getIdentifier().toString()))) {
                            literals.scan(constructor.getArguments(), null);
                        }
                        return super.visitNewClass(constructor, unused);
                    }
                }.scan(unit, null);
            }
        }
        assertTrue(violations.isEmpty(), () -> String.join("\n", violations));
    }

    private static String simpleName(String qualified) {
        return qualified.substring(qualified.lastIndexOf('.') + 1);
    }
}
