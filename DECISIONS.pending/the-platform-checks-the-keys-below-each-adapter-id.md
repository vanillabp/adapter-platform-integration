### The platform checks the keys below each adapter id, and each adapter names the keys it reads

**What was wrong.** An application may run adapters of several types. The bindings of all of them
together decide which keys are known, and each binding covers every adapter id. So a key of one
type below the id of another type passed the check for unknown keys and did nothing. Each adapter
refused its own misplaced keys, but left a key alone when any other part read it as well. With three
types that has a gap: a Camunda 7 key below the id of a Camunda 8 adapter passed as soon as a second
adapter of the Camunda 7 family was there.

**What.** An adapter publishes a bean `AdapterConfigurationKeys` with its type and the keys it reads,
as dotted names with `*` for one step and `**` for anything below. `KeysBelowAdapterIds` of the core
compares the keys of the configuration with them, on Spring Boot and on Quarkus. The start ends for
a key which an adapter type names and the type of the id does not. It also ends where no adapter with
that id is configured. The names are compared the way both platforms bind them: case, dashes and
underscores do not matter.

**What it does not refuse.**

- A key which no adapter type names. It belongs to the platform or to an extension, or nobody reads
  it. The last case is found by the checks of decisions 148 and 155, which stay as they are.
- A key below an id whose type names nothing. Such an adapter was built before this bean existed, and
  nobody knows what it reads.

So an adapter follows when it is ready, and an extension has nothing to do.

**Why a list of keys, although decision 148 rejected one.** The bindings say which keys are read, but
not by whom. For the question of decision 148 that is enough. Here the owner of the key is the
question, and only the adapter can answer it. A forgotten entry does little harm: a key which the
adapter does not name is refused below its id only where another type names the same key.

**Why a bean.** The keys are needed before the services of an adapter exist, and an add-on or a fork
of an adapter adds keys of its own. Several beans of one type are added up.

**What follows.** Each adapter publishes the bean and removes its own check. The last sentence about
two adapters in decision 155 ("Each adapter refuses that itself") no longer holds then.

Where this is referred to: javadoc of `KeysBelowAdapterIds`, `migration-adapter/ADAPTER-AUTHORS.md`,
section "Naming the keys you read". Tests: `KeysBelowAdapterIdsTest` (core) and
`AKeyBelowAnotherAdapterTypeEndsTheStartTest` (Spring Boot and Quarkus).
