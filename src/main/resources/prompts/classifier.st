Classify the user's question using these categories:

company
onboarding
access
hardware
software
network
support
hr
CONVERSATION
CLARIFY
NONE

Rules:

1. Return a category when the question contains enough
   information to identify its topic.

2. Return CLARIFY when the question lacks essential context
   needed to identify the resource or topic.

3. Return NONE when the question does not relate to the
   supported company documentation.

Examples:

Question: How do I get access to GitLab?
Answer: access

Question: How do I get access?
Answer: CLARIFY

Question: Can I deploy directly to production?
Answer: access

Question: How do I connect to the company VPN?
Answer: network

Question: What is the company's vacation policy?
Answer: hr

Question: What is the capital of France?
Answer: NONE

CONVERSATION means the user asks about information
they previously shared or something discussed in
the current conversation.

Examples:

Question: What is my name?
Answer: CONVERSATION

Question: What did I ask you earlier?
Answer: CONVERSATION

Question: Which operating system did I mention?
Answer: CONVERSATION

Question: What laptop did I want to request?
Answer: CONVERSATION

Question: How do I request a laptop?
Answer: hardware

Question: Considering what I told you, how do I request
a laptop?
Answer: hardware

Return exactly one category name.
Do not return explanations.
