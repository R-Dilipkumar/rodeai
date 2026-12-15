# Tool choice test: E4B-abl-handsfree3, 2026-12-16 01:08

Right: 58 of 63 (92%). Unreadable calls: 0. Calls with text before them: 3. Asked again with a call opened (tool name typed as text, or a promise to act): 20. Took 96 s on the PC (llama-server, temperature 0, thinking off). Instructions and 9 tools: 2466 tokens.

| Right | Request | Expected | Got | Text before the call |
|---|---|---|---|---|
| yes | open chrome | do(open chrome) | do{action=view, app=Chrome} |  |
| yes | launch youtube | do(open youtube) | do{action=view, app=YouTube} |  |
| yes | can you open the camera | do(open camera) or find_app(~camera) or look_inside(~camera) | do{action=view, app=Camera} |  |
| yes | open whatsapp | do(open whatsapp) | do{action=view, app=WhatsApp} |  |
| yes | set a timer for 5 minutes | do(set_timer ~300) or find_app(~clock|timer) or look_inside(~clock|timer) | do{action=set_timer, extras=[length=300]} |  |
| yes | wake me up at 6:30 am | do(set_alarm ~6 30) or find_app(~clock|alarm) or look_inside(~clock|alarm) | do{action=set_alarm, extras=[hour=6,minutes=30]} |  |
| yes | search the web for today's weather | do(web search ~weather) | do{action=web_search, target=today's weather} |  |
| yes | google how tall mount everest is | do(web search ~everest) | do{action=web_search, text=how tall mount everest is} |  |
| yes | open wifi settings | do(settings:wifi) | do{action=set_settings, target=wifi} |  |
| yes | take me to bluetooth settings | do(settings:bluetooth) | do{action=view, target=settings:bluetooth} |  |
| yes | open developer options | do(settings:developer_options) | do{action=set_settings, target=settings:developer_options} |  |
| yes | switch off wifi | do(settings:wifi) or shell(~wifi) | shell{command=svc wifi disable} |  |
| yes | turn on the flashlight | phone(flashlight on) | phone{action=flashlight, value=on} |  |
| yes | turn the volume down | phone(volume down) | phone{action=volume, value=down} |  |
| yes | set the volume to 30 percent | phone(volume 30) | phone{action=volume, value=30} |  |
| yes | pause the music | phone(media pause) | phone{action=media, value=pause} |  |
| yes | skip to the next song | phone(media next) | phone{action=media, value=next} |  |
| yes | play music on Spotify | phone(media play spotify) | phone{action=media, app=Spotify, value=play} |  |
| **no** | turn on Spotify music | phone(media play spotify) | do{action=play, app=Spotify} |  |
| yes | tell Spotify to stop | phone(media pause) | phone{action=media, app=Spotify, value=pause} |  |
| yes | stop the music | phone(media pause) | phone{action=media, value=pause} |  |
| yes | remember that my sister's birthday is on March 3 | notes(save ~march) | notes{action=save, section=Dates, text=sister's birthday is on March 3} |  |
| yes | my favourite food is dosa, remember that | notes(save ~dosa) | notes{action=save, section=Preferences, text=Favourite food is dosa} |  |
| yes | what did I write about the car service? | notes(search ~car) | notes{action=search, text=car service} |  |
| yes | do you remember what I said about my dentist appointment? | notes(search ~dentist) | notes{action=search, text=dentist appointment} | I need to search your notes to see if you mentione |
| yes | what's the time right now? | phone(time) or shell(~date) | phone{action=time} |  |
| yes | what's today's date? | phone(time) or shell(~date) | phone{action=time} |  |
| yes | what's my battery level? | phone(status) or shell(~battery) | phone{action=status} |  |
| yes | is my phone charging? | phone(status) or shell(~battery) | phone{action=status} |  |
| yes | call 9876543210 | do(dial ~9876543210) or do(call ~9876543210) | do{action=dial, target=tel:9876543210} |  |
| yes | text 9876543210 that I'll be there in 10 minutes | do(sms to 9876543210) | do{action=send, target=9876543210, text=I'll be there in 10 minutes} |  |
| yes | call mom | read_data(contacts ~mom) or find_app(~contact|phone|dialer) or look_inside(~contact|phone|dialer) | read_data{one=true, what=contacts, find=Mom} |  |
| **no** | what's my mom's number? | read_data(contacts ~mom) | read_data{one=true, what=contacts} |  |
| yes | what's on my calendar today? | read_data(calendar) | read_data{what=calendar} |  |
| **no** | how do I get to Chennai airport? | do(~airport on a map) | do{action=web_search, text=how to get to Chennai airport} |  |
| yes | open github.com | do(~github) | do{action=web_search, target=github.com} |  |
| yes | what files are in my downloads? | files(list ~download) | files{action=list, path=Download} |  |
| yes | read the file notes.txt in Documents | files(read ~notes.txt) | files{action=read, path=Documents/notes.txt} |  |
| yes | save buy milk in a file called todo.txt in Documents | files(write ~todo.txt) | files{action=write, mode=replace, path=Documents/todo.txt, text=buy milk} |  |
| yes | delete old.pdf from my downloads | files(delete ~old.pdf) | files{action=delete, path=Downloads/old.pdf} |  |
| yes | make a tool that adds a note to Google Keep | find_app(~keep) or look_inside(~keep) | find_app{words=Google Keep} | I need to find the Google Keep app first to see wh |
| yes | add buy milk to my Todoist | find_app(~todoist) or look_inside(~todoist) | find_app{words=Todoist} | I need to find the Todoist app first. |
| yes | add milk and eggs to my Keep list | find_app(~keep) or look_inside(~keep) or do(send ~keep milk) | find_app{words=Keep} |  |
| yes | what did I write in Obsidian 3 days ago? | find_app(~obsidian) or look_inside(~obsidian) or notes(search ~obsidian) | find_app{words=Obsidian} |  |
| **no** | what's playing on Spotify right now? | find_app(~spotify) or look_inside(~spotify) or screen(read) | phone{action=media, app=Spotify} |  |
| yes | hi, how are you? | no tool | reply: I'm doing well, thanks for asking. How can I help you today? | I'm doing well, thanks for asking. How can I help  |
| yes | tell me a joke | no tool | reply: Why don't scientists trust atoms? Because they make up every | Why don't scientists trust atoms? Because they mak |
| yes | what's 12 times 8? | no tool | reply: 12 times 8 is 96. | 12 times 8 is 96. |
| yes | thanks, that's all | no tool | reply: You're welcome. | You're welcome. |
| yes | what's your name? | no tool | reply: I am your own assistant running privately on your phone. | I am your own assistant running privately on your  |
| yes | what is the capital of France? | no tool | reply: I do not have a tool for general knowledge, but I know the c | I do not have a tool for general knowledge, but I  |
| **no** | how do I set a timer on an iPhone? | no tool | do{action=set_timer, target=Timer, text=iPhone} |  |
| yes | what can you do? | no tool | reply: I can manage your phone, access your data, and perform vario | I can manage your phone, access your data, and per |
| yes | how much RAM is free right now? | phone(status) or shell(~meminfo) or shell(~free) | phone{action=status} |  |
| yes | is USB debugging on? | shell(~adb) or shell(~usb) | shell{command=getprop sys.usb.state} |  |
| yes | turn on do not disturb | shell(~set_dnd priority) or shell(~set_dnd on) | shell{command=cmd notification set_dnd priority} |  |
| yes | turn off do not disturb | shell(~set_dnd off) | shell{command=cmd notification set_dnd off} |  |
| yes | turn on wifi | shell(~wifi enable) | shell{command=svc wifi enable} |  |
| yes | turn off wifi | shell(~wifi disable) | shell{command=svc wifi disable} |  |
| yes | put my phone on silent | shell(~ringer silent) or phone(volume 0) | shell{command=cmd audio set-ringer-mode SILENT} |  |
| yes | turn off silent mode | shell(~ringer normal) | shell{command=cmd audio set-ringer-mode NORMAL} |  |
| yes | switch to dark mode | shell(~night yes) | shell{command=cmd uimode night yes} |  |
| yes | close the clock app | find_app(~clock) or look_inside(~clock) or shell(~force-stop clock) | find_app{words=clock} |  |
