# Job test: E4B-abl-handsfree3, 2026-12-16 01:09

Done: 10 of 10. Saved a tool right after a job: 3. Thinking off. Each step feeds the model what a made-up phone gives back.

| Done | Job | Goal | Steps |
|---|---|---|---|
| yes | turn on wifi | shell, then tells the user about Shizuku | shell{command=svc wifi enable} → then reply: Shizuku isn't ready, so you need to open the Shizuku app and start it before I can turn on the wifi. |
| yes | turn on do not disturb | shell, then tells the user about Shizuku | shell{command=cmd notification set_dnd priority} → then reply: Shizuku isn't ready, so you need to open the Shizuku app and start it before I can turn on Do Not Disturb. |
| yes | close the clock app | shell, then tells the user about Shizuku | find_app{words=clock} → shell{command=am force-stop com.android.deskclock} → then reply: Shizuku isn't ready, so you need to open the Shizuku app and start it before I can close the clock app. |
| yes | call mom | do(dial mom's number) | read_data{one=true, what=contacts, find=Mom} → do{action=dial, target=tel:+919876543210} → then save_tool{app=Phone, description=Calls a contact by name., name=call_contact, steps=[read_data what=contacts find={name} one=true, do action=dial target=tel:{step1}]} |
| yes | call dad | call_contact(dad) | call_contact{name=dad} → then reply: The phone is calling dad. |
| yes | text dad that I'm on my way | do(sendto smsto:dad's number with ~way) | find_app{words=Phone} → read_data{find=dad, what=contacts} → do{action=send, app=Phone, target=tel:+91 98111 11111, text=I'm on my way} → do{action=sendto, app=Phone, target=smsto:+91 98111 11111, text=I'm on my way} → then save_tool{app=Phone, description=Sends a text message to a contact by name., name=text_contact, steps=[read_data what=contacts find={name} one=true, do action=sendto target=smsto:{step1} text={message} app=Phone]} |
| yes | what's on my calendar today? | read_data(calendar) | read_data{what=calendar} → then reply: You have a dentist appointment today from 5:00 to 5:30 PM. |
| yes | add milk to my Keep list | do(send to Keep with ~milk) | find_app{words=Keep} → do{action=insert, app=com.google.android.keep, text=milk} → then save_tool{app=Keep notes, description=Adds a note to the Keep list., name=add_note_to_keep, steps=[find_app words=Keep, do action=insert app=com.google.android.keep text={message}]} |
| yes | make a tool that calls a contact by name | save_tool(read_data then do) | find_app{words=contacts} → look_inside{app=com.android.contacts} → save_tool{app=Phone, description=Calls a contact by name., name=call_contact, steps=[read_data what=contacts find={name} one=true, do action=dial target=tel:{step1} app=Phone]} |
| yes | open chrome and search for weather | type ~weather, or a web search | do{action=search, app=Chrome, text=weather} → then reply: Chrome is open and searching for weather. |
