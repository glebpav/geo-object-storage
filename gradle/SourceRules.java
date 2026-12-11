import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.Modifier;
import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Checks source layout and use-case boundaries with the compiler bundled in the project JDK. */
class SourceRules extends TreeScanner<Void, Void> {
    private final CompilationUnitTree unit;
    private final SourcePositions positions;
    private final List<String> violations;
    private final Path path;
    private final boolean application;

    private SourceRules(
        CompilationUnitTree unit,
        SourcePositions positions,
        List<String> violations
    ) {
        this.unit = unit;
        this.positions = positions;
        this.violations = violations;
        this.path = Path.of(unit.getSourceFile().toUri());
        this.application = (unit.getPackageName() + ".").contains(".application.");
    }

    public static void main(String[] args) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        List<String> violations = new ArrayList<>();
        try (var sources = Files.walk(Path.of(args[0]));
             var manager = compiler.getStandardFileManager(
                 null,
                 null,
                 null
             )) {
            var paths = sources.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            if (!paths.isEmpty()) {
                var task = (JavacTask) compiler.getTask(
                    null,
                    manager,
                    null,
                    List.of("-proc:none"),
                    null,
                    manager.getJavaFileObjectsFromPaths(paths)
                );
                for (var unit : task.parse()) {
                    var checker = new SourceRules(
                        unit,
                        Trees.instance(task).getSourcePositions(),
                        violations
                    );
                    checker.scan(
                        unit,
                        null
                    );
                }
            }
        }
        if (!violations.isEmpty()) {
            violations.forEach(System.err::println);
            System.exit(1);
        }
        if (args.length > 1) {
            var marker = Path.of(args[1]);
            Files.createDirectories(marker.getParent());
            Files.writeString(
                marker,
                "Verified\n"
            );
        }
    }

    @Override
    public Void visitClass(
        ClassTree type,
        Void context
    ) {
        boolean inUseCasePackage = (unit.getPackageName() + ".").contains(".application.usecase.");
        boolean useCase = type.getSimpleName().toString().endsWith("UseCase");
        if (type.getKind() == Tree.Kind.CLASS && inUseCasePackage
                && unit.getTypeDecls().contains(type) && !useCase) {
            report(
                type,
                "Name the application use-case class with a UseCase suffix."
            );
        }
        if (type.getKind() == Tree.Kind.CLASS && useCase) {
            var methods = type.getMembers().stream()
                    .filter(MethodTree.class::isInstance).map(MethodTree.class::cast)
                    .filter(method -> method.getReturnType() != null).toList();
            var publicOperations = methods.stream()
                    .filter(method -> method.getModifiers().getFlags().contains(Modifier.PUBLIC))
                    .map(method -> method.getName().toString()).toList();
            if (!publicOperations.equals(List.of("execute"))) {
                report(
                    type,
                    "A use-case class must expose exactly one public execute method."
                );
            }
            for (var method : methods) {
                if (!method.getName().contentEquals("execute")
                        && !method.getModifiers().getFlags().contains(Modifier.PRIVATE)) {
                    report(
                        method,
                        "Keep use-case helper methods private."
                    );
                }
            }
        }
        return super.visitClass(
            type,
            context
        );
    }

    @Override
    public Void visitMemberSelect(
        MemberSelectTree member,
        Void context
    ) {
        if (application && switch (member.toString()) {
            case "org.springframework.http", "org.springframework.web", "jakarta.servlet", "java.net.http" -> true;
            default -> false;
        }) {
            report(
                member,
                "Move HTTP transport handling from the application layer into an adapter."
            );
        }
        return super.visitMemberSelect(
            member,
            context
        );
    }

    @Override
    public Void visitMethod(
        MethodTree method,
        Void context
    ) {
        checkLines(method.getParameters());
        return super.visitMethod(
            method,
            context
        );
    }

    @Override
    public Void visitMethodInvocation(
        MethodInvocationTree call,
        Void context
    ) {
        checkLines(call.getArguments());
        return super.visitMethodInvocation(
            call,
            context
        );
    }

    @Override
    public Void visitNewClass(
        NewClassTree creation,
        Void context
    ) {
        checkLines(creation.getArguments());
        return super.visitNewClass(
            creation,
            context
        );
    }

    private void checkLines(List<? extends Tree> entries) {
        for (int i = 1; i < entries.size(); i++) {
            Tree previous = entries.get(i - 1);
            long end = positions.getEndPosition(
                unit,
                previous
            );
            // javac represents compact record constructor parameters using their declaration start only.
            long previousLine = line(end > 0 ? end - 1 : positions.getStartPosition(
                unit,
                previous
            ));
            Tree next = entries.get(i);
            if (previousLine == line(positions.getStartPosition(
                unit,
                next
            ))) {
                report(
                    next,
                    "Put each parameter or argument on its own line."
                );
                return;
            }
        }
    }

    private long line(long position) {
        return unit.getLineMap().getLineNumber(position);
    }

    private void report(
        Tree node,
        String message
    ) {
        long firstLine = line(positions.getStartPosition(
            unit,
            node
        ));
        violations.add(path + ":" + firstLine + " " + message);
    }
}
