package routeengine.route;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import routeengine.graph.EdgeList;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;

class ConcurrentSearchTest {
    private static final int THREADS = 8;
    private static final int PAIRS = 500;

    @Test
    void manySearchesAtOnceOnOneRouterGiveTheSequentialAnswers() throws Exception {
        Graph g = GraphBuilder.build(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), true).graph();
        RoadIndex index = new RoadIndex(g);
        Random random = new Random(1);
        int[][] asked = new int[PAIRS][];
        for (int i = 0; i < PAIRS; i++) { // shape points, so that searches start and end mid-road
            int a = random.nextInt(g.geomLat.length);
            int b = random.nextInt(g.geomLat.length);
            asked[i] = new int[] {g.geomLat[a], g.geomLon[a], g.geomLat[b], g.geomLon[b]};
        }
        for (SearchRouter router : List.of(SearchRouter.dijkstra(g), SearchRouter.aStar(g))) {
            List<List<Object>> sequential = new ArrayList<>();
            for (int[] pair : asked) {
                sequential.add(answer(index, router, pair));
            }
            // Daemon threads and a time limit: a search whose state is overwritten may never end.
            ExecutorService pool = Executors.newFixedThreadPool(THREADS, task -> {
                Thread thread = new Thread(task);
                thread.setDaemon(true);
                return thread;
            });
            try {
                CountDownLatch together = new CountDownLatch(THREADS);
                List<Future<Integer>> workers = new ArrayList<>();
                for (int t = 0; t < THREADS; t++) {
                    int first = t * PAIRS / THREADS; // each thread asks every pair, from its own starting point
                    workers.add(pool.submit(() -> {
                        together.countDown();
                        together.await();
                        int wrong = 0;
                        for (int k = 0; k < PAIRS; k++) {
                            int i = (first + k) % PAIRS;
                            wrong += answer(index, router, asked[i]).equals(sequential.get(i)) ? 0 : 1;
                        }
                        return wrong;
                    }));
                }
                int wrong = 0;
                for (Future<Integer> worker : workers) {
                    wrong += worker.get(30, TimeUnit.SECONDS);
                }
                assertEquals(0, wrong, "answers that differ from the sequential ones");
            } finally {
                pool.shutdownNow();
            }
        }
    }

    /** Time, distance, work and path: everything a caller sees, comparable with equals. */
    private static List<Object> answer(RoadIndex index, SearchRouter router, int[] pair) {
        Router.Route route = router.route(index.snap(pair[0], pair[1]).orElseThrow(),
                index.snap(pair[2], pair[3]).orElseThrow()).orElseThrow();
        return List.of(route.millis(), route.meters(), route.work(),
                java.util.Arrays.toString(route.latE7()), java.util.Arrays.toString(route.lonE7()));
    }
}
