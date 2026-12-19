### A file of the neutral BPMN location holds plain BPMN, and an adapter neither relies on nor silently drops what a BPMS adds

**What was open.** `AdapterDeploymentService.readBpmn` gets `isVanillaBpBpmn`. It is `true` for a
file of `vanillabp.resources-location`, the location which is the same for every BPMS, and `false`
for a location configured at one adapter or derived for it. No adapter read it, and the javadoc only
said so. An adapter author outside this workspace could not tell whether that was on purpose or a
duty our adapters forgot. A later release plans a VanillaBP BPMN dialect: a model carries element
ids only, and the adapter adds what its BPMS needs. The flag is kept for that dialect, so it needs a
meaning now which the dialect can build on.

**What.**

- **The file.** A file of the neutral location holds plain BPMN 2.0: the elements and attributes of
  the BPMN 2.0 namespaces, the diagram included. It holds no attribute and no extension element of
  a BPMS, such as `camunda:asyncBefore` or `zeebe:taskDefinition`. An attribute which only a
  modelling tool reads, such as the execution platform the Camunda Modeler writes on `definitions`,
  changes nothing a BPMS does. It is allowed. The text of an expression is not covered here.
  `accept-expressions-in-the-model` decides about it.
- **The adapter never relies on BPMS content in such a file.** Deploying, wiring and running work
  from the standard BPMN and the element ids. Whatever else its BPMS needs, the adapter derives from
  them or takes from its configuration. Where it cannot do that for an element, it ends the start.
  The message names the file, the element and the adapter's own resources location as the way out.
- **The adapter refuses BPMS content in such a file.** The message names the file, the element, the
  attribute or extension element, and the adapter's own resources location. It never drops such
  content without a word.
- **The bridge for 2.x.** An adapter which honoured such content in 2.0 may warn once per file
  instead, with the same message, and keep honouring it. Then an application which starts on 2.0
  keeps starting. The VanillaBP BPMN dialect turns the warning into the refusal.

**Why this and not less.** Two weaker contracts were possible. "Accept whatever the BPMS can run"
says nothing an adapter author can act on, and every adapter would accept a different set. "Ignore
what you do not need" makes a model run differently from what it says. `camunda:asyncBefore` moves a
transaction boundary, and an adapter which drops it changes the behaviour of a workflow without a
word. That breaks the rule that the start says what is wrong. A refusal can be relaxed later, when
the dialect says which of these things it allows. An acceptance cannot be tightened without ending
the start of applications which work. So the strict form is the one which keeps the dialect free.

**Why the bridge.** The three adapters of 2.0 read a file of the neutral location like any other
file, in their own dialect. An application may have put a model written for one BPMS there, and it
runs. A refusal in a minor release would end its start. The warning tells it the same thing, and the
start goes on.

**What it means for the platform.** The platform does not read the file. It passes the flag, and
`DeploymentServiceTest` shows that each kind of location hands the adapter its own value. Which
namespaces belong to a BPMS only an adapter knows.

Where this is referred to: the javadoc of `AdapterDeploymentService.readBpmn`, and
`migration-adapter/ADAPTER-AUTHORS.md`, section 2.1.
