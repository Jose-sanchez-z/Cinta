function paint(words){
  const walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);
  const nodes=[];
  while(walker.nextNode()) nodes.push(walker.currentNode);
  for(const node of nodes) {
    if(node.parentElement.closest('script,pre,mark,button')) continue;
    const word=words.find(w=>w && node.data.includes(w));
    if(!word) continue;
    const match=node.splitText(node.data.indexOf(word));
    match.splitText(word.length);
    const mark=document.createElement('mark');
    match.replaceWith(mark);mark.appendChild(match);
  }
}
function prepare(){
  for(const pre of document.querySelectorAll('pre')){
    let code=pre.querySelector('code');
    if(!code){code=document.createElement('code');code.textContent=pre.textContent;pre.replaceChildren(code)}
    const bar=document.createElement('div'),button=document.createElement('button');
    bar.className='bar';bar.textContent=code.className.replace('language-','')||'Código';
    button.textContent='Copiar';button.onclick=()=>{Cinta.copy(code.textContent);button.textContent='Copiado'};
    bar.appendChild(button);pre.prepend(bar);
    if(code.textContent.length<80000) hljs.highlightElement(code);
    else code.classList.add('hljs');
  }
}
